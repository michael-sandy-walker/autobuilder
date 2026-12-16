package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
class GoalEntityMappingTest {

    @Test
    void everyCommittedStatusThePlannerCanHoldMapsAndTheOthersFailLoudly() {
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE))
                .isEqualTo(GoalStatus.ACTIVE);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED))
                .isEqualTo(GoalStatus.COMPLETED);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED))
                .isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED))
                .isEqualTo(GoalStatus.SUBSUMED);
        // Early fenced imports encoded a subsumed goal as CANCELLED.
        assertThat(GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CANCELLED))
                .isEqualTo(GoalStatus.SUBSUMED);
        // Suspended work would be selected as ACTIVE; nothing produces either status yet.
        assertThatThrownBy(() -> GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUSPENDED))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("SUSPENDED");
        assertThatThrownBy(() -> GoalEntityMapping.plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CREATED))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CREATED");
    }

    @Test
    void aCommittedStatusIsPutOnThePlannersGoalAndAReopenedGoalLosesItsBank() {
        var goal = new GoalEntity("debits", "Record debits", "planner", GoalType.SUBGOAL, "root");
        var decided = java.time.Instant.parse("2026-12-07T10:00:00Z");
        var fulfilled = new GoalLifecycleCommands.CommittedGoal("debits", "root", false, "Record debits",
                java.util.List.of("Records a debit"), false, GoalStatus.COMPLETED, decided, "debit observed",
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE);

        assertThat(GoalEntityMapping.applyCommittedStatus(goal, fulfilled)).isTrue();
        assertThat(goal.getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(goal.getCompleted()).isEqualTo(decided);
        assertThat(goal.getResolution()).isEqualTo("debit observed");
        assertThat(GoalEntityMapping.applyCommittedStatus(goal, fulfilled)).as("already as committed").isFalse();

        goal.getMetadata().put("criteriaPassStatus", java.util.Map.of("1", true));
        var reopened = new GoalLifecycleCommands.CommittedGoal("debits", "root", false, "Record debits",
                java.util.List.of("Records a debit"), false, GoalStatus.ACTIVE, decided.plusSeconds(60), "reopened",
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE);

        assertThat(GoalEntityMapping.applyCommittedStatus(goal, reopened)).isTrue();
        assertThat(goal.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(goal.getCompleted()).isNull();
        assertThat(goal.getResolution()).isNull();
        assertThat(goal.getMetadata()).doesNotContainKey("criteriaPassStatus");
    }

}
