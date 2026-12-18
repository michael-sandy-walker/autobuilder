package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;

/**
 * The planner's goal objects for tests outside this package that build a state by hand: production readers get a
 * {@link com.walpro.autobuilder.run.goal.GoalView} and cannot change a goal (T4-MD step 1).
 */
public final class GoalEntities {

    private GoalEntities() {}

    public static GoalEntity goal(GoalFixture planner, String id) {
        return planner.goalEntity(id);
    }

    public static GoalEntity root(GoalFixture planner) {
        return planner.rootGoalEntity();
    }

    public static GoalEntity current(GoalFixture planner) {
        return planner.currentSubGoalEntity();
    }
}
