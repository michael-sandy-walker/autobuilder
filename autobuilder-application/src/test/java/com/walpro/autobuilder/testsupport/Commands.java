package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalCommands;
import com.walpro.autobuilder.goal.GoalFixture;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * T4-MD step 8: the goal commands a test's goals write through -- the fixture's own, so a goal created here is in its
 * tree; for a mocked fixture a mock answering as the fixture was stubbed (see {@link Owners}), for verifying the writes.
 */
public final class Commands {

    private Commands() {
    }

    public static GoalCommands of(GoalFixture goals) {
        return Owners.of(goals, GoalCommands.class, g -> g.commands);
    }

    /** Replaces a real fixture's commands with a spy over them everywhere they are held; call it first. */
    public static GoalCommands spied(GoalFixture goals) {
        GoalCommands spy = Mockito.spy(of(goals));
        ReflectionTestUtils.setField(goals, "commands", spy);
        for (Object owner : new Object[]{goals.workItems, goals.claims, goals.progression}) {
            ReflectionTestUtils.setField(owner, "commands", spy);
        }
        Object rootClosure = ReflectionTestUtils.getField(goals.progression, "rootClosure");
        ReflectionTestUtils.setField(rootClosure, "commands", spy);
        return spy;
    }
}
