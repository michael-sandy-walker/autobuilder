package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.walpro.autobuilder.goal.GoalDisposition.ABANDONED;
import static com.walpro.autobuilder.goal.GoalDisposition.REOPENED;
import static com.walpro.autobuilder.goal.GoalDisposition.SUBSUMED;
import static com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE;
import static com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED;
import static com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED;
import static org.assertj.core.api.Assertions.assertThat;

/** T4-KO: what a checkpoint restore records for a goal, from its status at the point and now. */
class GoalRestoreDispositionsTest {

    @Test
    @DisplayName("a goal created after the point is retired as rewound out, whatever became of it")
    void aLaterGoalIsRetired() {
        assertThat(GoalLifecycleCommands.restoring(null, ACTIVE)).containsExactly(SUBSUMED);
        assertThat(GoalLifecycleCommands.restoring(null, FAILED)).containsExactly(SUBSUMED);
        assertThat(GoalLifecycleCommands.restoring(null, FULFILLED)).containsExactly(SUBSUMED);
        assertThat(GoalLifecycleCommands.restoring(null,
                com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED)).isEmpty();
    }

    @Test
    @DisplayName("an open goal closed since is reopened")
    void anOpenGoalClosedSinceIsReopened() {
        assertThat(GoalLifecycleCommands.restoring(ACTIVE, FULFILLED)).containsExactly(REOPENED);
        assertThat(GoalLifecycleCommands.restoring(ACTIVE, FAILED)).containsExactly(REOPENED);
        assertThat(GoalLifecycleCommands.restoring(ACTIVE, ACTIVE)).isEmpty();
    }

    @Test
    @DisplayName("a goal fulfilled at the point is not closed again on old evidence: it stays or becomes open")
    void aFulfilledGoalIsNeverClosedAgain() {
        assertThat(GoalLifecycleCommands.restoring(FULFILLED, ACTIVE)).isEmpty();
        assertThat(GoalLifecycleCommands.restoring(FULFILLED, FAILED)).containsExactly(REOPENED);
        assertThat(GoalLifecycleCommands.restoring(FULFILLED, FULFILLED)).isEmpty();
    }

    @Test
    @DisplayName("a goal given up or retired at the point is so again")
    void aClosedGoalIsClosedAgain() {
        assertThat(GoalLifecycleCommands.restoring(FAILED, ACTIVE)).containsExactly(ABANDONED);
        assertThat(GoalLifecycleCommands.restoring(FAILED, FULFILLED)).isEqualTo(List.of(REOPENED, ABANDONED));
        assertThat(GoalLifecycleCommands.restoring(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED, ACTIVE))
                .containsExactly(SUBSUMED);
    }
}
