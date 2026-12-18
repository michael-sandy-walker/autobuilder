package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.purpose.PurposeService;

/** T4-MD step 8: the project's inputs a test's goals read (see {@link Owners} for a mocked fixture). */
public final class Purpose {

    private Purpose() {
    }

    public static PurposeService of(GoalFixture goals) {
        return Owners.of(goals, PurposeService.class, GoalFixture::purpose);
    }
}
