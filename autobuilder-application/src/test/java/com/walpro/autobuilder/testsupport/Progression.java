package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalProgression;

/** T4-MD step 8: the goal progression of a test's goals (see {@link Owners} for a mocked fixture). */
public final class Progression {

    private Progression() {
    }

    public static GoalProgression of(GoalFixture goals) {
        return Owners.of(goals, GoalProgression.class, g -> g.progression);
    }
}
