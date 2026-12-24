package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.testsupport.CycleStepsOf;
import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.core.deliberation.DeliberationDecision;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.run.SignalType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
class AdaptiveExecutionStrategyOrderingTest {

    @Test
    void runCycle_ordersAgentsBySignalFitness_evolutionPlanner() {
        List<String> executionOrder = new ArrayList<>();
        CycleSteps engine = newEngine(executionOrder);

        CycleContextData ctx = CycleContextData.builder().build()
                .withCurrentGoalId("1")
                .withCurrentSubGoalId("2")
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 0.1, 0.1, "test"));

        engine.runCycle(ctx);

        assertThat(executionOrder).containsExactly("evolution", "planner");
    }

    @Test
    void runCycle_ordersAgentsBySignalFitness_plannerEvolution() {
        List<String> executionOrder = new ArrayList<>();
        CycleSteps engine = newEngine(executionOrder);

        CycleContextData ctx = CycleContextData.builder().build()
                .withCurrentGoalId("1")
                .withCurrentSubGoalId("2")
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.1, 0.1, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 1.0, 0.1, "test"));

        engine.runCycle(ctx);

        assertThat(executionOrder).containsExactly("planner", "evolution");
    }

    private static CycleSteps newEngine(List<String> executionOrder) {
        StepCoordinator evolutionAgent = newExecutionAgent(
                "evolution",
                Set.of(BasicSignals.ROLE_EVOLUTION),
                executionOrder
        );

        StepCoordinator plannerAgent = newExecutionAgent(
                "planner",
                Set.of(BasicSignals.ROLE_PLANNER),
                executionOrder
        );

        DeliberationService deliberationService = mock(DeliberationService.class);
        ExecutionEligibilityExplainer executionEligibilityExplainer = mock(ExecutionEligibilityExplainer.class);
        DeliberationExecutionGate gate = new DeliberationExecutionGate();

        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);

        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(),
                        DeliberationResult.noop("test")
                ));

        return CycleStepsOf.strategy(List.of(evolutionAgent, plannerAgent),
                new AdaptiveExecutionStrategy(deliberationService, gate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);
    }

    private static StepCoordinator newExecutionAgent(
            String name,
            Set<SignalType> supportedSignals,
            List<String> executionOrder
    ) {
        return new StepCoordinator() {
            @Override public String capability() { return name; }

            @Override
            public CycleContextData carryOut(CycleContextData ctx) {
                executionOrder.add(name);
                return ctx;
            }

        };
    }

    @Test
    void runCycle_whenAgentMerges_cycleEndsAndLaterRolesDoNotExecute() {
        List<String> executionOrder = new ArrayList<>();

        StepCoordinator evolutionAgent = new StepCoordinator() {
            @Override public String capability() { return "evolution"; }

            @Override
            public CycleContextData carryOut(CycleContextData ctx) {
                executionOrder.add("evolution");
                return ctx.withMerged(true); // shouldEndCycle => true
            }

        };

        StepCoordinator plannerAgent = new StepCoordinator() {
            @Override public String capability() { return "planner"; }

            @Override
            public CycleContextData carryOut(CycleContextData ctx) {
                executionOrder.add("planner");
                return ctx;
            }

        };

        DeliberationService deliberationService = mock(DeliberationService.class);
        ExecutionEligibilityExplainer executionEligibilityExplainer = mock(ExecutionEligibilityExplainer.class);
        DeliberationExecutionGate gate = new DeliberationExecutionGate();

        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);

        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));

        CycleSteps engine = CycleStepsOf.strategy(List.of(evolutionAgent, plannerAgent),
                new AdaptiveExecutionStrategy(deliberationService, gate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        CycleContextData ctx = CycleContextData.builder().build()
                .withCurrentGoalId("1")
                .withCurrentSubGoalId("2")
                // Ensure evolution runs first
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 0.9, 0.1, "test"));

        engine.runCycle(ctx);

        assertThat(executionOrder).containsExactly("evolution");
    }

    /** T4-AI-3: a halt signal raised DURING the cycle (PlanningCoordinator's empty-backlog-injection-
     *  limit raises GOAL_EXHAUSTED+SYSTEM_PAUSED mid-cycle) ends the cycle immediately — the
     *  remaining agents previously kept executing against a tree the producer had declared
     *  halted, honoring the halt one cycle late. */
    @Test
    void runCycle_haltSignalRaisedMidCycle_endsTheCycleBeforeRemainingAgents() {
        List<String> executionOrder = new ArrayList<>();

        // planner raises GOAL_EXHAUSTED during its own execution
        StepCoordinator haltingPlanner = new StepCoordinator() {
            @Override public String capability() { return "planner"; }
            @Override public CycleContextData carryOut(CycleContextData ctx) {
                executionOrder.add("planner");
                return ctx.withGoalExhaustedReason("empty-backlog-injection-limit");
            }
        };
        StepCoordinator evolutionAgent = newExecutionAgent("evolution", Set.of(BasicSignals.ROLE_EVOLUTION), executionOrder);

        DeliberationService deliberationService = mock(DeliberationService.class);
        ExecutionEligibilityExplainer executionEligibilityExplainer = mock(ExecutionEligibilityExplainer.class);
        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);
        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(),
                        com.walpro.autobuilder.run.DeliberationResult.noop("test")));

        CycleSteps engine = CycleStepsOf.strategy(List.of(haltingPlanner, evolutionAgent),
                new AdaptiveExecutionStrategy(deliberationService, new DeliberationExecutionGate(), executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        CycleContextData ctx = CycleContextData.builder().build()
                .withCurrentGoalId("1")
                .withCurrentSubGoalId("2")
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("planner", 1.0, 0.1, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.5, 0.1, "test"));

        engine.runCycle(ctx);

        assertThat(executionOrder)
                .as("evolution must not run after the planner declared the halt")
                .containsExactly("planner");
    }
}
