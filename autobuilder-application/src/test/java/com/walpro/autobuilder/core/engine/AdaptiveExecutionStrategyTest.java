package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.testsupport.CycleStepsOf;
import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.roles.evolution.CandidateCoordinator;
import com.walpro.autobuilder.roles.planner.PlanningCoordinator;
import com.walpro.autobuilder.core.deliberation.DeliberationDecision;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
class AdaptiveExecutionStrategyTest {

    private final DeliberationService deliberationService = mock(DeliberationService.class);
    private final ExecutionEligibilityExplainer executionEligibilityExplainer = mock(ExecutionEligibilityExplainer.class);
    private final DeliberationExecutionGate deliberationExecutionGate = new DeliberationExecutionGate();

    private CycleSteps newEngine(List<StepCoordinator> agents) {
        return CycleStepsOf.strategy(agents,
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);
    }

    @Test
    void runCycle_executesOnlyAgentsThatCanExecute() {
        // Context: enough state so your engine/fitness logic won’t NPE.
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 0.5, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.5, 0.05, "test"));

        // deliberation is deterministic for test
        DeliberationResult deliberationResult = DeliberationResult.noop("test");
        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), deliberationResult));

        // Two agents: one runs, one does not
        PlanningCoordinator runnable = mock(PlanningCoordinator.class);
        when(runnable.capability()).thenReturn("planner");
        when(executionEligibilityExplainer.canExecute(eq("planner"), any())).thenReturn(true);
        when(runnable.carryOut(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0)); // no-op

        CandidateCoordinator blocked = mock(CandidateCoordinator.class);
        when(blocked.capability()).thenReturn("evolution");
        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(false);

        CycleSteps engine = newEngine(List.of(runnable, blocked));

        CycleContextData out = engine.runCycle(ctx);

        assertThat(out).isNotNull();
        assertThat(out.deliberationResult()).isEqualTo(deliberationResult);

        verify(runnable, atLeastOnce()).carryOut(any());
        verify(blocked, never()).carryOut(any());
    }

    @Test
    void runCycle_skipsDeliberationAndReturnsEarly_whenGoalExhausted() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .withGoalExhaustedReason("test");

        PlanningCoordinator agent = mock(PlanningCoordinator.class);
        when(agent.capability()).thenReturn("planner");

        CycleSteps engine = newEngine(List.of(agent));

        CycleContextData out = engine.runCycle(ctx);

        verify(deliberationService, never()).deliberate(any());
        verify(agent, never()).carryOut(any());
        assertThat(com.walpro.autobuilder.run.DerivedFacts.goalExhausted(out)).isTrue();
    }

    // ── T1-DU: BUILD_BROKEN depresses planner/evaluation fitness ──

    @Test
    void runCycle_buildBroken_depressesPlannerFitnessRelativeToEvolution() {
        // Both agents have equal ROLE_* signals; BUILD_BROKEN must tip ranking toward evolution.
        // We verify via the order observed in agent_fitness_ranked behaviour event indirectly:
        // evolution must execute first when BUILD_BROKEN is active.
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 0.5, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.5, 0.05, "test"))
                .withBuildOutcome(new com.walpro.autobuilder.run.build.BuildOutcome(com.walpro.autobuilder.run.build.BuildResult.COMPILE_ERROR, "fixture", 0L, "mvn", null));

        DeliberationResult deliberationResult = DeliberationResult.noop("test");
        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), deliberationResult));

        PlanningCoordinator planner = mock(PlanningCoordinator.class);
        when(planner.capability()).thenReturn("planner");
        when(planner.carryOut(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0));
        when(executionEligibilityExplainer.canExecute(eq("planner"), any())).thenReturn(true);

        CandidateCoordinator evolution = mock(CandidateCoordinator.class);
        when(evolution.capability()).thenReturn("evolution");
        when(evolution.carryOut(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0));
        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(true);

        CycleSteps engine = newEngine(List.of(planner, evolution));

        var inOrder = inOrder(evolution, planner);
        engine.runCycle(ctx);

        // Evolution must have been called before planner.
        inOrder.verify(evolution).carryOut(any());
        inOrder.verify(planner).carryOut(any());
    }

    @Test
    void runCycle_skipsDeliberationAndReturnsEarly_whenSystemPaused() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .withPausedReason("test");

        PlanningCoordinator agent = mock(PlanningCoordinator.class);
        when(agent.capability()).thenReturn("planner");

        CycleSteps engine = newEngine(List.of(agent));

        CycleContextData out = engine.runCycle(ctx);

        verify(deliberationService, never()).deliberate(any());
        verify(agent, never()).carryOut(any());
        assertThat(com.walpro.autobuilder.run.DerivedFacts.systemPaused(out)).isTrue();
    }
}
