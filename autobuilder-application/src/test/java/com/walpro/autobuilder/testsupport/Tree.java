package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.goal.RequirementsView;
import com.walpro.autobuilder.goal.WorkItemIntake;

/**
 * T4-MD step 8: the owners a reader is given in place of the planner it used to read through -- a real fixture's own,
 * or for a mocked one, owners answering what the fixture mock was stubbed to (see {@link Owners}).
 */
public final class Tree {

    private Tree() {
    }

    public static GoalTree of(GoalFixture goals) {
        return Owners.of(goals, GoalTree.class, g -> g.tree);
    }

    public static RequirementsView requirements(GoalFixture goals) {
        return Owners.of(goals, RequirementsView.class, g -> g.requirements);
    }

    public static WorkItemIntake workItems(GoalFixture goals) {
        return Owners.of(goals, WorkItemIntake.class, g -> g.workItems);
    }
}
