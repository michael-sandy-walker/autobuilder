package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.roles.evolution.EvolutionAgent;
import com.walpro.autobuilder.roles.planner.PlannerAgent;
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

import com.walpro.autobuilder.run.ExecutionAgent;
class AdaptiveExecutionStrategyTest {

    private final DeliberationService deliberationService = mock(DeliberationService.class);
    private final ExecutionEligibilityExplainer executionEligibilityExplainer = mock(ExecutionEligibilityExplainer.class);
    private final DeliberationExecutionGate deliberationExecutionGate = new DeliberationExecutionGate();

    private ExecutionEngine newEngine(List<ExecutionAgent> agents) {
        return new ExecutionEngine(agents,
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
                .thenAnswer(inv -> new DeliberationDecision(inv.getArgument(0), deliberationResult));

        // Two agents: one runs, one does not
        PlannerAgent runnable = mock(PlannerAgent.class);
        when(runnable.name()).thenReturn("planner");
        when(runnable.role()).thenReturn("planner");
        when(executionEligibilityExplainer.canExecute(eq("planner"), any())).thenReturn(true);
        when(runnable.execute(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0)); // no-op

        EvolutionAgent blocked = mock(EvolutionAgent.class);
        when(blocked.name()).thenReturn("evolution");
        when(blocked.role()).thenReturn("evolution");
        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(false);

        ExecutionEngine engine = newEngine(List.of(runnable, blocked));

        CycleContextData out = engine.runCycle(ctx);

        assertThat(out).isNotNull();
        assertThat(out.deliberationResult()).isEqualTo(deliberationResult);

        verify(runnable, atLeastOnce()).execute(any());
        verify(blocked, never()).execute(any());
    }

    @Test
    void runCycle_skipsDeliberationAndReturnsEarly_whenGoalExhausted() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .withGoalExhaustedReason("test");

        PlannerAgent agent = mock(PlannerAgent.class);
        when(agent.role()).thenReturn("planner");

        ExecutionEngine engine = newEngine(List.of(agent));

        CycleContextData out = engine.runCycle(ctx);

        verify(deliberationService, never()).deliberate(any());
        verify(agent, never()).execute(any());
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
                .thenAnswer(inv -> new DeliberationDecision(inv.getArgument(0), deliberationResult));

        PlannerAgent planner = mock(PlannerAgent.class);
        when(planner.name()).thenReturn("planner");
        when(planner.role()).thenReturn("planner");
        when(planner.getSupportedSignals()).thenReturn(BasicSignals.PLANNER_SIGNALS);
        when(planner.execute(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0));
        when(executionEligibilityExplainer.canExecute(eq("planner"), any())).thenReturn(true);

        EvolutionAgent evolution = mock(EvolutionAgent.class);
        when(evolution.name()).thenReturn("evolution");
        when(evolution.role()).thenReturn("evolution");
        when(evolution.getSupportedSignals()).thenReturn(BasicSignals.EVOLUTION_SIGNALS);
        when(evolution.execute(any())).thenAnswer(inv -> inv.<CycleContextData>getArgument(0));
        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(true);

        ExecutionEngine engine = newEngine(List.of(planner, evolution));

        var inOrder = inOrder(evolution, planner);
        engine.runCycle(ctx);

        // Evolution must have been called before planner.
        inOrder.verify(evolution).execute(any());
        inOrder.verify(planner).execute(any());
    }

    @Test
    void runCycle_skipsDeliberationAndReturnsEarly_whenSystemPaused() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build()
                .withPausedReason("test");

        PlannerAgent agent = mock(PlannerAgent.class);
        when(agent.role()).thenReturn("planner");

        ExecutionEngine engine = newEngine(List.of(agent));

        CycleContextData out = engine.runCycle(ctx);

        verify(deliberationService, never()).deliberate(any());
        verify(agent, never()).execute(any());
        assertThat(com.walpro.autobuilder.run.DerivedFacts.systemPaused(out)).isTrue();
    }
}
