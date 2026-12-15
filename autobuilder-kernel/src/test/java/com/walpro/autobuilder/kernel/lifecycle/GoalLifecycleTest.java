package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded.Kind;
import org.junit.jupiter.api.Test;

import static com.walpro.autobuilder.kernel.domain.goal.GoalStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class GoalLifecycleTest {

    @Test
    void onlyAnActiveGoalCanBeFulfilled() {
        for (GoalStatus from : GoalStatus.values()) {
            assertThat(GoalLifecycle.permits(from, FULFILLED)).as(from.name()).isEqualTo(from == ACTIVE);
        }
    }

    @Test
    void aClosedGoalReturnsOnlyByReopeningAndLeavesOnlyBySubsumption() {
        for (GoalStatus closed : new GoalStatus[] {FULFILLED, FAILED, CANCELLED}) {
            assertThat(GoalLifecycle.afterDisposition(closed, Kind.REOPENED)).contains(ACTIVE);
            assertThat(GoalLifecycle.afterDisposition(closed, Kind.SUBSUMED)).contains(SUBSUMED);
            for (Kind kind : new Kind[] {Kind.ABANDONED, Kind.DELEGATED, Kind.GRADUATED, Kind.REGROUNDED}) {
                assertThat(GoalLifecycle.afterDisposition(closed, kind)).as(closed + " " + kind).isEmpty();
            }
        }
        assertThat(GoalLifecycle.afterDisposition(SUBSUMED, Kind.REOPENED)).contains(ACTIVE);
        assertThat(GoalLifecycle.afterDisposition(SUBSUMED, Kind.SUBSUMED)).isEmpty();
    }

    @Test
    void everyDispositionActsOnAnActiveGoal() {
        for (Kind kind : Kind.values()) {
            assertThat(GoalLifecycle.afterDisposition(ACTIVE, kind)).contains(kind.resultingStatus());
        }
    }
}
