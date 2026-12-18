package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalTreeSync;

/** T4-MD step 8: the tree sync of a test's goals (see {@link Owners} for a mocked fixture). */
public final class TreeSync {

    private TreeSync() {
    }

    public static GoalTreeSync of(GoalFixture goals) {
        return Owners.of(goals, GoalTreeSync.class, g -> g.sync);
    }
}
