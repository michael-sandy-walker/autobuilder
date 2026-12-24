package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4-MF: a strategy other than the adaptive one runs through the same engine: it only names the next step, and sees what
 * came of the last one.
 */
class ExecutionEngineTest {

    /** The attribution of model calls each step saw. */
    private final List<String> attributed = new ArrayList<>();

    private StepCoordinator coordinator(String capability, UnaryOperator<CycleContextData> work) {
        return new StepCoordinator() {
            @Override public String capability() { return capability; }
            @Override public CycleContextData carryOut(CycleContextData context) {
                attributed.add(LlmCallContext.currentRole());
                return work.apply(context);
            }
        };
    }

    private StepCoordinator coordinator(String capability) {
        return coordinator(capability, context -> context);
    }

    /** The smallest other strategy: the named capabilities in this order, whatever comes of them. */
    private static ExecutionStrategy inOrder(String... capabilities) {
        return (cycle, offered) -> new CyclePlan() {
            private final Iterator<String> left = List.of(capabilities).iterator();

            @Override public Opening opening() { return new Opening(cycle.signals(), cycle.deliberationResult()); }
            @Override public Step next(StrategyView now) {
                return left.hasNext() ? new Step.Use(left.next()) : new Step.EndCycle("done");
            }
        };
    }

    private CycleSteps steps(List<StepCoordinator> coordinators, ExecutionStrategy strategy, GoalTree tree) {
        return new CycleSteps(coordinators, new ExecutionEngine(strategy), mock(ExecutionEligibilityExplainer.class), tree, null);
    }

    private static CycleContextData cycle() {
        return CycleContextData.builder().currentGoalId("goal-1").cycleName("cycle-1").build();
    }

    @Test
    void anotherStrategysStepsAreCarriedOutInItsOrder_eachAttributedToItsCapability() {
        var all = List.of(coordinator("planner"), coordinator("evolution"), coordinator("evaluation"), coordinator("merge"));

        steps(all, inOrder("merge", "planner", "evolution", "planner"), null).runCycle(cycle());

        assertThat(attributed).containsExactly("merge", "planner", "evolution", "planner");
    }

    @Test
    void aStrategyCannotUseWhatTheRunDoesNotHave() {
        assertThatThrownBy(() -> steps(List.of(coordinator("evolution")), inOrder("publish"), null).runCycle(cycle()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Not a capability of this run: publish");
        assertThat(attributed).isEmpty();
    }

    @Test
    void aStrategyChoosesAgainFromWhatTheLastStepLedTo_andItsSignalsAreCarriedForIt() {
        var evolves = coordinator("evolution", context -> context.withMerged(attributed.size() == 3));
        ExecutionStrategy untilMerged = (cycle, offered) -> new CyclePlan() {
            @Override public Opening opening() { return new Opening(cycle.signals(), DeliberationResult.noop("none")); }
            @Override public Step next(StrategyView now) {
                return now.merged() ? new Step.EndCycle("merged") : new Step.Use("evolution");
            }
            @Override public Signals observe(String capability, StrategyView before, StrategyView after) {
                return after.signals().issue(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, capability, null));
            }
        };

        var out = steps(List.of(evolves), untilMerged, null).runCycle(cycle());

        assertThat(attributed).hasSize(3);
        assertThat(out.hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isTrue();
        assertThat(out.deliberationResult()).isNotNull();
    }

    @Test
    void aHaltedRunTakesNoStep() {
        steps(List.of(coordinator("evolution")), inOrder("evolution"), null).runCycle(cycle().withPausedReason("user-pause"));
        assertThat(attributed).isEmpty();
    }

    /** The planner moved on while a proposal waited: what judges and merges it still works on the subgoal it names. */
    @Test
    void aStepOnAProposalIsGivenTheSubgoalTheProposalNames_everyOtherStepTheCurrentOne() {
        var madeFor = new GoalEntity("made-for", "store ink", "planner", GoalType.SUBGOAL, "root");
        madeFor.setAcceptanceCriteria(List.of("ink is stored"));
        var tree = mock(GoalTree.class);
        when(tree.getGoalById("made-for")).thenReturn(madeFor);
        var seen = new LinkedHashMap<String, CycleContextData>();
        var all = Stream.of("planner", "evolution", "evaluation", "merge").map(name -> coordinator(name, context -> {
            seen.put(name, context);
            return context.withCurrentSubGoalId("just-added");
        })).toList();

        steps(all, inOrder("planner", "evolution", "evaluation", "merge"), tree).runCycle(cycle()
                .withCurrentSubGoalId("just-added").withCurrentSubGoalCriteria(List.of("other")).withProposalSubGoalId("made-for"));

        assertThat(seen.get("planner").currentSubGoalId()).isEqualTo("just-added");
        assertThat(seen.get("evolution").currentSubGoalId()).isEqualTo("just-added");
        for (String name : List.of("evaluation", "merge")) {
            assertThat(seen.get(name).currentSubGoalId()).isEqualTo("made-for");
            assertThat(seen.get(name).currentSubGoalDescription()).isEqualTo("store ink");
            assertThat(seen.get(name).currentSubGoalCriteria()).containsExactly("ink is stored");
        }
    }

    @Test
    void aStepOutsideTheStrategyIsCarriedOutOnlyWhenEligible() {
        var eligibility = mock(ExecutionEligibilityExplainer.class);
        when(eligibility.canExecute(eq("merge"), any())).thenReturn(false, true);
        var steps = new CycleSteps(List.of(coordinator("merge")), new ExecutionEngine(inOrder()), eligibility, null, null);

        steps.useWhenEligible("merge", cycle());
        assertThat(attributed).isEmpty();

        steps.useWhenEligible("merge", cycle());
        assertThat(attributed).containsExactly("merge");
    }

    @Test
    void twoCoordinatorsForOneCapabilityAreRefused() {
        assertThatThrownBy(() -> steps(List.of(coordinator("merge"), coordinator("merge")), inOrder(), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Set.copyOf(attributed)).isEmpty();
    }
}
