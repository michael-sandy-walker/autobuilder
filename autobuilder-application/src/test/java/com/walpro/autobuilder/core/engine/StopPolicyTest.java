package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalProgression;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4-MC step 5a: each stop decision is reached through {@link StopPolicy} alone, given the state that triggers it --
 * no service, no cycle.
 */
class StopPolicyTest {

    private final GoalProgression progression = mock(GoalProgression.class);
    private final StuckLayer stuck = mock(StuckLayer.class);
    private final com.walpro.autobuilder.client.LlmCircuitBreaker breaker = mock(com.walpro.autobuilder.client.LlmCircuitBreaker.class);
    private final com.walpro.autobuilder.build.TreeCompiler compiler = mock(com.walpro.autobuilder.build.TreeCompiler.class);
    private final com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService criteria =
            mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
    private final StopPolicy policy = new StopPolicy(
            Settings.of(v -> { v.zeroWorkLimit = 3; v.plannerEmptyOutputLimit = 2; }), progression, stuck, breaker, compiler, criteria);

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
        assertThat(policy.afterBuildBlockedCycle(idleWithBrokenBuild())).isEmpty();
        assertThat(policy.afterBuildBlockedCycle(idleWithBrokenBuild())).isEmpty();
        assertThat(policy.afterBuildBlockedCycle(idleWithBrokenBuild()))
                .contains(new StopPolicy.Halt("build-blocked-deadlock", true, 3));
    }

    @Test
    void anyWorkOrABuildThatIsNotBrokenEndsTheZeroWorkStreak() {
        policy.afterBuildBlockedCycle(idleWithBrokenBuild());
        policy.afterBuildBlockedCycle(idleWithBrokenBuild());
        policy.afterBuildBlockedCycle(idleWithBrokenBuild().toBuilder().merged(true).build());
        assertThat(policy.counters().consecutiveZeroWorkCycles()).isZero();

        policy.afterBuildBlockedCycle(idleWithBrokenBuild());
        policy.afterBuildBlockedCycle(CycleContextData.builder().cycleName("cycle-2").build());
        assertThat(policy.counters().consecutiveZeroWorkCycles()).isZero();
    }

    @Test
    void aPlannerWhoseProposalsAreAllBlockedAsksForALastLookAtTheLimit() {
        assertThat(policy.afterPlannerOutput(plannerAllSkipped())).isEqualTo(StopPolicy.PlannerStall.NONE);
        assertThat(policy.afterPlannerOutput(plannerAllSkipped())).isEqualTo(StopPolicy.PlannerStall.VERIFY_BEFORE_HALT);
        assertThat(policy.plannerStallHalt()).isEqualTo(new StopPolicy.Halt("planner-output-truncated", true, 2));
    }

    @Test
    void finishedWorkFoundAtTheLastLookEndsThePlannerStall() {
        policy.afterPlannerOutput(plannerAllSkipped());
        policy.afterPlannerOutput(plannerAllSkipped());
        policy.plannerStallBroken();
        assertThat(policy.afterPlannerOutput(plannerAllSkipped())).isEqualTo(StopPolicy.PlannerStall.NONE);
    }

    @Test
    void aMergeEndsThePlannerStall() {
        policy.afterPlannerOutput(plannerAllSkipped());
        policy.afterPlannerOutput(plannerAllSkipped().toBuilder().merged(true).build());
        assertThat(policy.counters().consecutivePlannerEmptyOutputCycles()).isZero();
    }

    @Test
    void aWithdrawnVerifierPausesWithoutGivingTheGoalUp_andOnlyWhileItIsWithdrawn() {
        var context = CycleContextData.builder().cycleName("c").build();
        when(compiler.withheld()).thenReturn(Optional.of("verification is REVOKED in the project journal"));
        assertThat(policy.checkWithdrawn(context)).contains(new StopPolicy.Halt(StopPolicy.VERIFIER_WITHDRAWN, false, 1));
        assertThat(policy.checkWithdrawn(context.withPausedReason("user-pause"))).isEmpty();

        when(compiler.withheld()).thenReturn(Optional.empty());
        assertThat(policy.checkWithdrawn(context)).isEmpty();
        when(criteria.withheld()).thenReturn(Optional.of("criteria-judgement is SUSPENDED in the project journal"));
        assertThat(policy.checkWithdrawn(context)).contains(new StopPolicy.Halt(StopPolicy.CRITERIA_JUDGE_WITHDRAWN, false, 1));
    }

    @Test
    void aWithdrawnTestWriterPausesTheRun_andTheWritingGoesOnOnceItIsAllowedAgain() {
        var context = CycleContextData.builder().cycleName("c").build();
        var derived = mock(com.walpro.autobuilder.goal.DerivedTests.class);
        policy.useDerivedTests(derived);
        when(derived.withheld()).thenReturn(Optional.of("test-writing is REVOKED in the project journal"));
        assertThat(policy.checkWithdrawn(context)).contains(new StopPolicy.Halt(StopPolicy.DERIVED_TESTS_WITHDRAWN, false, 1));
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.DERIVED_TESTS_WITHDRAWN)).isFalse();
        org.mockito.Mockito.verify(derived, org.mockito.Mockito.never()).goOn();

        when(derived.withheld()).thenReturn(Optional.empty());
        assertThat(policy.checkWithdrawn(context)).isEmpty();
        org.mockito.Mockito.verify(derived).goOn();
    }

    @Test
    void aRequirementNoKeptTestAnswersHaltsUnlessTheGoalIsAlreadyExhausted() {
        when(progression.unanswerableAtClosure()).thenReturn(Optional.of("GET /x returns 200"));
        assertThat(policy.unanswerableAtClosure(CycleContextData.builder().cycleName("c").build()))
                .contains(new StopPolicy.Halt(StopPolicy.UNANSWERABLE_HALT, true, 1));
        assertThat(policy.unanswerableAtClosure(CycleContextData.builder().cycleName("c")
                .goalExhaustedReason("exhaustion-runaway").build())).isEmpty();
    }

    @Test
    void anUnresolvedDiagnosisPausesWithoutExhaustingAndIsTakenEvenWhenTheCycleAlreadyPauses() {
        when(stuck.takePauseRequest()).thenReturn(Optional.of("diagnosis-request-unresolved"));
        assertThat(policy.unresolvedDiagnosis(CycleContextData.builder().cycleName("c").build()))
                .contains(new StopPolicy.Halt("diagnosis-request-unresolved", false, 1));

        assertThat(policy.unresolvedDiagnosis(CycleContextData.builder().cycleName("c")
                .pausedReason("user-pause").build())).isEmpty();
        verify(stuck, org.mockito.Mockito.times(2)).takePauseRequest();
    }

    private static CycleContextData stagnatingOn(String subGoalId) {
        return CycleContextData.builder().cycleName("cycle-1").currentSubGoalId(subGoalId).build();
    }

    @Test
    void stagnationWithoutACurrentSubgoalIsNotCounted() {
        assertThat(policy.afterStagnatingCycle(stagnatingOn(null))).isEqualTo(StopPolicy.Stagnation.NO_SUBGOAL);
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
    }

    @Test
    void stagnationTurnsTheBreakerOnAtFiveAndAsksForALastLookAtTen() {
        for (int i = 1; i < StopPolicy.STAGNATION_BREAKER_THRESHOLD; i++) {
            assertThat(policy.afterStagnatingCycle(stagnatingOn("sub-1"))).isEqualTo(StopPolicy.Stagnation.RECOVER);
        }
        for (int i = StopPolicy.STAGNATION_BREAKER_THRESHOLD; i < StopPolicy.STAGNATION_PAUSE_THRESHOLD; i++) {
            assertThat(policy.afterStagnatingCycle(stagnatingOn("sub-1"))).isEqualTo(StopPolicy.Stagnation.BREAKER);
        }
        assertThat(policy.afterStagnatingCycle(stagnatingOn("sub-1"))).isEqualTo(StopPolicy.Stagnation.VERIFY_BEFORE_HALT);
        assertThat(policy.stagnationHalt()).isEqualTo("stagnation-runaway");
    }

    @Test
    void aRescueAMergeOrAChangeOfCourseStartsTheStagnationAgain() {
        policy.afterStagnatingCycle(stagnatingOn("sub-1"));
        policy.stagnationRescued();
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
        policy.afterStagnatingCycle(stagnatingOn("sub-1"));
        policy.merged();
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
        policy.afterStagnatingCycle(stagnatingOn("sub-1"));
        policy.stagnationReset();
        assertThat(policy.counters().consecutiveStagnatingCyclesWithoutMerge()).isZero();
    }

    @Test
    void aMergingSubgoalsGiveUpIsPostponedAtMostThreeTimes() {
        assertThat(policy.postponeGiveUp("sub-1", 0)).isTrue();
        assertThat(policy.postponeGiveUp("sub-1", 2)).isTrue();
        assertThat(policy.postponeGiveUp("sub-1", StopPolicy.MAX_POSTPONED_GIVE_UPS)).isFalse();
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
        assertThat(policy.givenUp("c")).isEqualTo(new StopPolicy.GiveUp(4, false));
        assertThat(policy.mayRestructure()).as("one more would reach the cap: the give-up wins").isFalse();
        assertThat(policy.givenUp("d")).isEqualTo(new StopPolicy.GiveUp(5, true));
    }

    @Test
    void aBreakerPauseLiftsOnlyOnceTheBreakerIsClosedAgain() {
        var paused = CycleContextData.builder().cycleName("c").pausedReason(StopPolicy.LLM_BREAKER_PAUSE_REASON).build();
        when(breaker.isOpen()).thenReturn(true);
        assertThat(policy.breakerCooldownOver(paused)).isFalse();
        assertThat(policy.breakerOpen()).contains(StopPolicy.LLM_BREAKER_PAUSE_REASON);
        when(breaker.isOpen()).thenReturn(false);
        assertThat(policy.breakerCooldownOver(paused)).isTrue();
        assertThat(policy.breakerOpen()).isEmpty();
        assertThat(policy.breakerCooldownOver(paused.withPausedReason("user-pause"))).as("a person's pause stays").isFalse();
    }

    @Test
    void onlyHaltsThatJudgeThePathMayBeAnsweredByARewind() {
        assertThat(policy.rewindsInsteadOfHalting("stagnation-runaway")).isTrue();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.ROOT_EXHAUSTION)).isTrue();
        assertThat(policy.rewindsInsteadOfHalting("user-pause")).isFalse();
        assertThat(policy.rewindsInsteadOfHalting("diagnosis-request-unresolved")).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.UNANSWERABLE_HALT)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.VERIFIER_WITHDRAWN)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.LLM_BREAKER_PAUSE_REASON)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(null)).isFalse();
    }

    @Test
    void theStreaksArePutBackFromAPoint() {
        policy.restore(new StopPolicy.Counters(2, 1, 0, 0, Map.of()));
        assertThat(policy.afterBuildBlockedCycle(idleWithBrokenBuild())).isPresent();
        policy.restore(null);
        assertThat(policy.counters()).isEqualTo(new StopPolicy.Counters(0, 0, 0, 0, Map.of()));
    }
}
