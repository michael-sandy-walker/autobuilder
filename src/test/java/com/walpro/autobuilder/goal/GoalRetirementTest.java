package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
class GoalRetirementTest {

    private final Map<String, GoalEntity> goals = new LinkedHashMap<>();

    private GoalEntity goal(String id, String parent, GoalStatus status) {
        var goal = new GoalEntity(id, "work " + id, "planner", parent == null ? GoalType.GOAL : GoalType.SUBGOAL, parent);
        goal.setStatus(status);
        goals.put(id, goal);
        return goal;
    }

    @Test
    void aChildKeepsItsMergedWorkUnlessAMergeOfItWasSuppressedSince() {
        assertThat(GoalRetirement.keepsMergedWork(2, 0)).isTrue();
        assertThat(GoalRetirement.keepsMergedWork(2, 1)).isFalse();
        assertThat(GoalRetirement.keepsMergedWork(0, 0)).isFalse();
    }

    @Test
    void aKeptChildGoesToTheReviewersMatchElseAnActiveGrandparentElseTheRoot() {
        goal("root", null, GoalStatus.ACTIVE);
        goal("feature", "root", GoalStatus.ACTIVE);
        var givenUp = goal("part", "feature", GoalStatus.GIVEN_UP);

        assertThat(GoalRetirement.adoptiveParent("other", givenUp, goals, "root")).isEqualTo("other");
        assertThat(GoalRetirement.adoptiveParent(null, givenUp, goals, "root")).isEqualTo("feature");
        goals.get("feature").setStatus(GoalStatus.GIVEN_UP);
        assertThat(GoalRetirement.adoptiveParent(null, givenUp, goals, "root")).isEqualTo("root");
        assertThat(GoalRetirement.adoptiveParent("part", givenUp, goals, "root")).isEqualTo("root");
    }

    @Test
    void reactivatingAGoalReopensItAndEveryClosedGoalAboveItNearestFirst() {
        goal("root", null, GoalStatus.COMPLETED);
        goal("feature", "root", GoalStatus.ACTIVE);
        goal("part", "feature", GoalStatus.GIVEN_UP);

        assertThat(GoalRetirement.reopenedByReactivating("part", goals)).containsExactly("part", "root");
        assertThat(GoalRetirement.reopenedByReactivating("feature", goals)).containsExactly("root");
        assertThat(GoalRetirement.reopenedByReactivating("unknown", goals)).isEmpty();
    }

    @Test
    void aParentIsExhaustedWhenAMajorityOfItsChildrenWereGivenUpAndNoneCompleted() {
        assertThat(GoalRetirement.exhaustionThreshold(4, 2)).isEqualTo(3);
        assertThat(GoalRetirement.exhaustionThreshold(2, 2)).isEqualTo(2);
        assertThat(GoalRetirement.parentExhausted(3, 0, 3)).isTrue();
        assertThat(GoalRetirement.parentExhausted(3, 1, 3)).isFalse();
        assertThat(GoalRetirement.parentExhausted(2, 0, 3)).isFalse();
    }

    @Test
    void anExhaustedGoalsUnmetCriteriaAreDividedOnlyWhenAtLeastTwoDistinctOnesRemain() {
        assertThat(GoalRescope.criteriaToDivide(List.of(" returns 404 ", "returns 404", "returns 201", " ")))
                .containsExactly("returns 404", "returns 201");
        assertThat(GoalRescope.criteriaToDivide(List.of("returns 404", "returns 404 "))).isEmpty();
        assertThat(GoalRescope.residueDescription("Implement loans"))
                .isEqualTo("Implement the remaining unmet behaviour of: Implement loans");
        assertThat(GoalRescope.dividedDescription("Implement loans", "returns 404"))
                .isEqualTo("Implement a single behaviour of [Implement loans]: returns 404");
    }
}
