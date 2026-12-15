package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GoalProgressTest {

    @Test
    void aRolledBackCycleHoldsFirstThenAScopeMismatchThenAnOutOfScopeChange() {
        assertThat(GoalProgress.hold(true, true, true)).contains(GoalProgress.Hold.ROLLED_BACK);
        assertThat(GoalProgress.hold(false, true, true)).contains(GoalProgress.Hold.SUBGOAL_SCOPE_MISMATCH);
        assertThat(GoalProgress.hold(false, false, true)).contains(GoalProgress.Hold.OUT_OF_SCOPE);
        assertThat(GoalProgress.hold(false, false, false)).isEmpty();
    }

    @Test
    void aGoalClosesFromItsBankOnlyAfterMergingWorkAndWithNothingActiveBelowIt() {
        assertThat(GoalProgress.closesFromBank(true, 1, true)).isTrue();
        assertThat(GoalProgress.closesFromBank(true, 0, true)).isFalse();
        assertThat(GoalProgress.closesFromBank(true, 1, false)).isFalse();
        assertThat(GoalProgress.closesFromBank(false, 1, true)).isFalse();
    }

    @Test
    void aFulfilledVerdictWaitsForItsFirstMergeUnlessTheCodeWasAlreadyThere() {
        assertThat(GoalProgress.awaitsMerge(true, false, 0)).isTrue();
        assertThat(GoalProgress.awaitsMerge(true, true, 0)).isFalse();
        assertThat(GoalProgress.awaitsMerge(true, false, 2)).isFalse();
        assertThat(GoalProgress.awaitsMerge(false, false, 0)).isFalse();
        assertThat(GoalProgress.fulfillmentResolution(0.9, "ok")).isEqualTo("fulfilled (score=0.90): ok");
    }
}
