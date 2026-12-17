package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
class NextGoalSelectionTest {

    private final Map<String, GoalEntity> goals = new LinkedHashMap<>();
    private int clock;

    private GoalEntity goal(String id, String parent, GoalStatus status) {
        var goal = new GoalEntity(id, "work " + id, "planner", parent == null ? GoalType.GOAL : GoalType.SUBGOAL, parent);
        goal.setStatus(status);
        goal.setCreated(Instant.EPOCH.plusSeconds(clock++));
        goal.setMetadata(new HashMap<>(Map.of(GoalWorkingState.PLANNING_RUN, 2)));
        goals.put(id, goal);
        return goal;
    }

    private NextGoalSelection selection(String current, int cap) {
        return new NextGoalSelection(goals, "root", current, cap, 2);
    }

    @Test
    void theFirstActiveLeafIsTakenDepthFirstInCreationOrderPastACompletedSibling() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("a", "root", GoalStatus.COMPLETED);
        goal("b", "root", GoalStatus.ACTIVE);
        goal("b1", "b", GoalStatus.COMPLETED);
        goal("b2", "b", GoalStatus.ACTIVE);
        goal("c", "root", GoalStatus.ACTIVE);

        assertThat(selection(null, 0).firstActiveLeaf("root")).isEqualTo("b2");
        assertThat(selection("b2", 0).children("root")).extracting(GoalEntity::getId).containsExactly("a", "b", "c");
    }

    @Test
    void afterAGoalComesItsNextActiveSiblingAndThenItsParentForADecision() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("b", "root", GoalStatus.ACTIVE);
        goal("b1", "b", GoalStatus.COMPLETED);
        goal("b2", "b", GoalStatus.ACTIVE);
        goal("b3", "b", GoalStatus.ACTIVE);

        assertThat(selection("b1", 0).nextAfter("b1")).isEqualTo("b2");
        goals.get("b2").setStatus(GoalStatus.COMPLETED);
        goals.get("b3").setStatus(GoalStatus.GIVEN_UP);
        assertThat(selection("b2", 0).nextAfter("b2")).isEqualTo("b");
        // Below the root nothing follows a top-level goal; the caller then looks for any active leaf.
        assertThat(selection("b", 0).nextAfter("b")).isNull();
    }

    @Test
    void afterAFinishedGoalComesWhatFollowsElseItsParentIsPlannedOnceWhenNoBranchAboveHasWorkLeft() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("a", "root", GoalStatus.ACTIVE);
        goal("a1", "a", GoalStatus.COMPLETED);
        goal("a2", "a", GoalStatus.ACTIVE);
        assertThat(selection("a1", 0).afterFinished("a1"))
                .isEqualTo(new NextGoalSelection.AfterFinished("a2", null));

        goals.get("a2").setStatus(GoalStatus.COMPLETED);
        goals.get("a").setStatus(GoalStatus.COMPLETED);
        assertThat(selection("a2", 0).afterFinished("a2"))
                .isEqualTo(new NextGoalSelection.AfterFinished(null, "a"));

        // Work left in a branch above: no re-plan, the caller looks for that work instead.
        goal("b", "root", GoalStatus.ACTIVE);
        assertThat(selection("a2", 0).afterFinished("a2"))
                .isEqualTo(new NextGoalSelection.AfterFinished(null, null));

        // A branch is re-planned once.
        goals.get("b").setStatus(GoalStatus.COMPLETED);
        goals.get("root").getMetadata().put(GoalWorkingState.PLANNED_ONCE, true);
        assertThat(selection("a2", 0).afterFinished("a2"))
                .isEqualTo(new NextGoalSelection.AfterFinished(null, null));
    }

    @Test
    void theAdmissionCapAdmitsTheCurrentLeafFirstThenTheOldest() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("a", "root", GoalStatus.ACTIVE);
        goal("b", "root", GoalStatus.ACTIVE);
        goal("c", "root", GoalStatus.ACTIVE);

        assertThat(selection(null, 2).heldByAdmission()).containsExactly("c");
        assertThat(selection("c", 2).heldByAdmission()).containsExactly("b");
        assertThat(selection("c", 1).firstActiveLeaf("root")).isEqualTo("c");
        assertThat(selection(null, 0).heldByAdmission()).isEmpty();
    }

    @Test
    void anActiveGoalLeftUnderAGivenUpParentByAnEarlierRunIsStale() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("dead", "root", GoalStatus.GIVEN_UP);
        var leftOver = goal("left-over", "dead", GoalStatus.ACTIVE);
        leftOver.getMetadata().put(GoalWorkingState.PLANNING_RUN, 1);
        var replacement = goal("replacement", "dead", GoalStatus.ACTIVE);

        assertThat(selection(null, 0).isStaleOrphan(leftOver)).isTrue();
        assertThat(selection(null, 0).isStaleOrphan(replacement)).isFalse();
        assertThat(selection(null, 0).isStaleOrphan(goals.get("dead"))).isFalse();
    }
}
