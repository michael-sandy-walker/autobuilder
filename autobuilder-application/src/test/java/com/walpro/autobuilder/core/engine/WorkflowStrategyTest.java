package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.ParticipationWindow;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.testsupport.CycleStepsOf;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The plain workflow over the real engine and the real facts, with capabilities that only change the cycle's record. */
class WorkflowStrategyTest {

    private static final int CYCLES = 3;
    private static final int GIVE_UPS = 2;
    private static final int IDLE = 2;

    private final FileVariantCollector variants = mock(FileVariantCollector.class);
    private final GoalTree tree = mock(GoalTree.class);
    private final ExecutionEligibilityExplainer facts = new ExecutionEligibilityExplainer(variants, tree);
    private final WorkflowStrategy workflow = new WorkflowStrategy(facts, CYCLES, GIVE_UPS, IDLE);
    private final List<String> used = new ArrayList<>();

    private UnaryOperator<CycleContextData> planner = c -> c;
    private UnaryOperator<CycleContextData> evolution = c -> c.withEvolutionRanThisCycle(true).withProjectDiff(mock(ProjectDiffResult.class));
    private UnaryOperator<CycleContextData> evaluation = c -> {
        when(variants.hasAnyVariant(any())).thenReturn(true);
        return c;
    };
    private UnaryOperator<CycleContextData> merge = c -> c.withMerged(true);

    @BeforeEach
    void aSubgoalIsInWork() {
        inWork("sub-1");
    }

    private void inWork(String id) {
        when(tree.getCurrentSubGoal()).thenReturn(id == null ? null : new GoalEntity(id, "a subgoal", "planner", GoalType.SUBGOAL, "root"));
    }

    private static CycleContextData on(String subGoalId) {
        return CycleContextData.builder().cycleName("cycle-1").currentGoalId("root").currentSubGoalId(subGoalId).build();
    }

    private CycleContextData run(CycleContextData cycle) {
        used.clear();
        // given to the engine in another order than the workflow's
        CycleSteps steps = CycleStepsOf.strategy(List.of(step("merge", c -> merge.apply(c)), step("evaluation", c -> evaluation.apply(c)),
                step("evolution", c -> evolution.apply(c)), step("planner", c -> planner.apply(c))), workflow, facts);
        return steps.endCycle(steps.runCycle(cycle), true);
    }

    private StepCoordinator step(String capability, UnaryOperator<CycleContextData> work) {
        return new StepCoordinator() {
            @Override public String capability() { return capability; }
            @Override public CycleContextData carryOut(CycleContextData context) {
                used.add(capability);
                return work.apply(context);
            }
        };
    }

    /** Every change is refused: nothing is merged and the subgoal stays open. */
    private void refuseEveryChange() {
        evaluation = c -> c;
    }

    @Test
    void aSubgoalInWorkIsChangedJudgedAndMerged() {
        run(on("sub-1"));
        assertThat(used).containsExactly("evolution", "evaluation", "merge");
    }

    @Test
    void withNoSubgoalItPlansFirst_andGoesOnWithWhatThePlannerMadeCurrent() {
        planner = c -> {
            inWork("new");
            return c.withCurrentSubGoalId("new");
        };
        inWork(null);
        run(on(null));
        assertThat(used).containsExactly("planner", "evolution", "evaluation", "merge");
    }

    @Test
    void whatWasNotChangedIsNotJudged_andWhatWasRefusedIsNotMerged() {
        evolution = c -> c;
        run(on("sub-1"));
        assertThat(used).containsExactly("evolution");

        evolution = c -> c.withEvolutionRanThisCycle(true).withProjectDiff(mock(ProjectDiffResult.class));
        refuseEveryChange();
        run(on("sub-1"));
        assertThat(used).containsExactly("evolution", "evaluation");
    }

    @Test
    void aChangeAcceptedEarlierIsMergedBeforeAnythingNewIsMade() {
        when(variants.hasAnyVariant(any())).thenReturn(true);
        run(on("sub-1"));
        assertThat(used).containsExactly("merge");
    }

    @Test
    void whileTheBuildIsBrokenOnlyItsRepairGoesOn() {
        var block = mock(com.walpro.autobuilder.core.build.BuildBlock.class);
        when(block.isActive(any())).thenReturn(true);
        facts.setBuildBlock(block);
        run(on("sub-1"));
        assertThat(used).isEmpty();
    }

    @Test
    void aSubgoalStillOpenAfterItsCyclesIsReportedExhausted_andStartsAnewAfterThat() {
        refuseEveryChange();
        for (int i = 0; i < CYCLES; i++) {
            assertThat(run(on("sub-1")).hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED)).isFalse();
        }

        var reported = run(on("sub-1"));
        assertThat(used).isEmpty();
        assertThat(reported.hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED)).isTrue();
        assertThat(workflow.afterCycle(reported)).isEmpty();

        assertThat(run(on("sub-1")).hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED)).isFalse();
        assertThat(used).isNotEmpty();
    }

    @Test
    void aMergeThatLeavesTheSubgoalOpenCountsToo_oneThatFinishesItDoesNot() {
        run(on("sub-1"));
        assertThat(workflow.counters().subgoalRetryCount()).isEqualTo(Map.of("sub-1", 1));

        merge = c -> c.withMerged(true).withSubgoalPromoted(true).withCurrentSubGoalId("sub-2");
        run(on("sub-1"));
        assertThat(workflow.counters().subgoalRetryCount()).isEmpty();
    }

    @Test
    void nothingAskedForInOneCycleIsLeftInTheNext() {
        var left = workflow.startCycle(on("sub-1")
                .issueRequest(ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "evaluation", 5))
                .grantWindow(ParticipationWindow.of("planner", 1.0, 0.1, "interpretation")));
        assertThat(left.requests().isEmpty()).isTrue();
        assertThat(left.windows().isEmpty()).isTrue();
    }

    @Test
    void cyclesThatFindNothingToDoStopTheRunUnlessWorkIsFinished() {
        inWork(null);
        assertThat(workflow.afterCycle(run(on(null)))).isEmpty();
        var stop = workflow.afterCycle(run(on(null))).orElseThrow();
        assertThat(used).containsExactly("planner");
        assertThat(stop).returns(WorkflowStrategy.NOTHING_TO_DO, Stop::reason).returns(true, Stop::lastLook).returns(true, Stop::exhausts);

        workflow.rescued(stop);
        assertThat(workflow.afterCycle(run(on(null)))).isEmpty();
    }

    @Test
    void anExhaustedSubgoalIsGivenUp_andGiveUpsInARowWithoutAMergeAreARunaway() {
        assertThat(workflow.retry("a", 5)).isFalse();
        assertThat(workflow.mayRestructure()).isFalse();
        assertThat(workflow.postponeGiveUp("a", 0)).isFalse();

        assertThat(workflow.givenUp("a").runaway()).isFalse();
        workflow.merged();
        assertThat(workflow.givenUp("b").runaway()).isFalse();
        assertThat(workflow.givenUp("c")).isEqualTo(new Continuation.GiveUp(2, true));
    }

    @Test
    void whatItCountedIsPutBackFromAPoint() {
        var counted = new Continuation.Counters(1, 0, 0, 1, Map.of("sub-1", CYCLES));
        workflow.restore(counted);
        assertThat(workflow.counters()).isEqualTo(counted);
        assertThat(run(on("sub-1")).hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED)).isTrue();

        workflow.restore(null);
        assertThat(workflow.counters()).isEqualTo(new Continuation.Counters(0, 0, 0, 0, Map.of()));
    }
}
