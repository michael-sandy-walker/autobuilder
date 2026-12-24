package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.testsupport.Settings;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Each of the adaptive strategy's decisions about going on, given the state that triggers it -- no service, no cycle. */
class AdaptiveContinuationTest {

    private final AdaptiveContinuation policy = new AdaptiveContinuation(
            Settings.of(v -> { v.zeroWorkLimit = 3; v.plannerEmptyOutputLimit = 2; }));

    private static final BuildOutcome BROKEN = new BuildOutcome(BuildResult.COMPILE_ERROR, "fixture", 0L, "mvn", null);

    private static CycleContextData idleWithBrokenBuild() {
        return CycleContextData.builder().cycleName("cycle-1").buildOutcome(BROKEN).build();
    }

    private static CycleContextData plannerAllSkipped() {
        return CycleContextData.builder().cycleName("cycle-1")
                .plannerOutcome(new PlannerOutcome(true, List.of("a"), List.of(), "", Map.of(), null))
                .skippedGoals(List.of("a")).build();
    }

    @Test
    void zeroWorkWithABrokenBuildHaltsAtTheLimit() {
        assertThat(policy.afterCycle(idleWithBrokenBuild())).isEmpty();
        assertThat(policy.afterCycle(idleWithBrokenBuild())).isEmpty();
        assertThat(policy.afterCycle(idleWithBrokenBuild()))
                .get()
                .returns("build-blocked-deadlock", Stop::reason).returns(true, Stop::exhausts).returns(3, Stop::streak)
                .returns(false, Stop::lastLook);
    }

    @Test
    void anyWorkOrABuildThatIsNotBrokenEndsTheZeroWorkStreak() {
        policy.afterCycle(idleWithBrokenBuild());
        policy.afterCycle(idleWithBrokenBuild());
        policy.afterCycle(idleWithBrokenBuild().toBuilder().merged(true).build());
        assertThat(policy.counters().consecutiveZeroWorkCycles()).isZero();

        policy.afterCycle(idleWithBrokenBuild());
        policy.afterCycle(CycleContextData.builder().cycleName("cycle-2").build());
        assertThat(policy.counters().consecutiveZeroWorkCycles()).isZero();
    }

    @Test
    void aPlannerWhoseProposalsAreAllBlockedAsksForALastLookAtTheLimit() {
        assertThat(policy.afterCycle(plannerAllSkipped())).isEmpty();
        assertThat(policy.afterCycle(plannerAllSkipped())).get()
                .returns("planner-output-truncated", Stop::reason).returns(true, Stop::exhausts).returns(2, Stop::streak)
                .returns(true, Stop::lastLook);
    }

    @Test
    void finishedWorkFoundAtTheLastLookEndsThePlannerStall() {
        policy.afterCycle(plannerAllSkipped());
        policy.rescued(policy.afterCycle(plannerAllSkipped()).orElseThrow());
        assertThat(policy.afterCycle(plannerAllSkipped())).isEmpty();
    }

    @Test
    void aMergeEndsThePlannerStall() {
        policy.afterCycle(plannerAllSkipped());
        policy.afterCycle(plannerAllSkipped().toBuilder().merged(true).build());
        assertThat(policy.counters().consecutivePlannerEmptyOutputCycles()).isZero();
    }

    private static CycleContextData stagnatingOn(String subGoalId) {
        return CycleContextData.builder().cycleName("cycle-1").currentSubGoalId(subGoalId).build();
    }

    @Test
    void stagnationWithoutACurrentSubgoalIsNotCountedAndAsksForNothing() {
        var cycle = stagnatingOn(null);
        assertThat(policy.afterStagnatingCycle(cycle))
                .isEqualTo(new Continuation.Recovery(Optional.empty(), false, cycle.signals()));
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
    }

    @Test
    void stagnationTurnsTheBreakerOnAtFiveAndStopsAtTenUnlessWorkIsFinished() {
        for (int i = 1; i < AdaptiveContinuation.STAGNATION_PAUSE_THRESHOLD; i++) {
            var asked = policy.afterStagnatingCycle(stagnatingOn("sub-1"));
            assertThat(asked.stop()).isEmpty();
            assertThat(asked.breakerOn()).isEqualTo(i >= AdaptiveContinuation.STAGNATION_BREAKER_THRESHOLD);
        }
        assertThat(policy.afterStagnatingCycle(stagnatingOn("sub-1")).stop()).get()
                .returns("stagnation-runaway", Stop::reason).returns(false, Stop::exhausts).returns(true, Stop::lastLook);
    }

    @Test
    void aStagnatingCycleAsksForAnotherPlanAndSomethingDifferent_aGiveUpForAnotherPlanOnly() {
        var asked = policy.afterStagnatingCycle(stagnatingOn("sub-1")).signals().requests();
        assertThat(asked.hasOpen(BasicSignals.REPLAN_REQUESTED)).isTrue();
        assertThat(asked.hasOpen(BasicSignals.DIVERGENCE_REQUEST)).isTrue();

        var afterGiveUp = policy.afterGiveUp(stagnatingOn("sub-1")).requests();
        assertThat(afterGiveUp.hasOpen(BasicSignals.REPLAN_REQUESTED)).isTrue();
        assertThat(afterGiveUp.hasOpen(BasicSignals.DIVERGENCE_REQUEST)).isFalse();
    }

    @Test
    void aPlanAlreadyAskedForIsNotAskedForAgain() {
        var cycle = stagnatingOn("sub-1").issueRequest(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 0.7, "earlier", 5));
        assertThat(policy.afterGiveUp(cycle)).isEqualTo(cycle.signals());
        assertThat(policy.afterStagnatingCycle(cycle).signals().requests().urgency(BasicSignals.REPLAN_REQUESTED)).isEqualTo(0.7);
    }

    @Test
    void aRescueAMergeOrAFulfilledSubgoalStartsTheStagnationAgain() {
        policy.restore(new Continuation.Counters(0, 0, 9, 0, Map.of()));
        policy.rescued(policy.afterStagnatingCycle(stagnatingOn("sub-1")).stop().orElseThrow());
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
        policy.afterStagnatingCycle(stagnatingOn("sub-1"));
        policy.merged();
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
        policy.afterStagnatingCycle(stagnatingOn("sub-1"));
        policy.subgoalFulfilled();
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
    }

    @Test
    void aMergingSubgoalsGiveUpIsPostponedAtMostThreeTimes() {
        assertThat(policy.postponeGiveUp("sub-1", 0)).isTrue();
        assertThat(policy.postponeGiveUp("sub-1", 2)).isTrue();
        assertThat(policy.postponeGiveUp("sub-1", AdaptiveContinuation.MAX_POSTPONED_GIVE_UPS)).isFalse();
    }

    @Test
    void aRequiredSubgoalGetsOneRetryPerUnmetCriterion() {
        assertThat(policy.retry("sub-1", 2)).isTrue();
        assertThat(policy.retry("sub-1", 2)).isTrue();
        assertThat(policy.retry("sub-1", 2)).isFalse();
        policy.merged();
        assertThat(policy.retry("sub-1", 2)).as("a merge refreshes the budget").isTrue();
    }

    @Test
    void giveUpsAndRestructuresInARowRunAwayAtTheCap() {
        // the default cap is 5 subgoals exhausted in a row without a merge
        policy.givenUp("a");
        policy.restructured();
        policy.givenUp("b");
        assertThat(policy.mayRestructure()).isTrue();
        assertThat(policy.givenUp("c")).isEqualTo(new Continuation.GiveUp(4, false));
        assertThat(policy.mayRestructure()).as("one more would reach the cap: the give-up wins").isFalse();
        assertThat(policy.givenUp("d")).isEqualTo(new Continuation.GiveUp(5, true));
    }

    @Test
    void theStreaksArePutBackFromAPoint() {
        policy.restore(new Continuation.Counters(2, 1, 0, 0, Map.of()));
        assertThat(policy.afterCycle(idleWithBrokenBuild())).isPresent();
        policy.restore(null);
        assertThat(policy.counters()).isEqualTo(new Continuation.Counters(0, 0, 0, 0, Map.of()));
    }
}
