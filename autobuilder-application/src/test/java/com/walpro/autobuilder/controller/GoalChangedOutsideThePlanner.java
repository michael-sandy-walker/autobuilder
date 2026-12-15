package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalView;

/**
 * A known violation for {@code ArchitectureRulesTest}: controller code that turns a goal it was given to read back
 * into the planner's object and closes it.
 */
public final class GoalChangedOutsideThePlanner {

    private GoalChangedOutsideThePlanner() {
    }

    static void close(GoalView goal) {
        ((GoalEntity) goal).setStatus(GoalStatus.COMPLETED);
    }
}
