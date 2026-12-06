package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
}
