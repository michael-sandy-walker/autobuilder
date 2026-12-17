package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalCommands;
import com.walpro.autobuilder.goal.GoalPlannerService;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * T4-MD step 8: the goal commands a test's planner writes through -- the one it was built with, so a goal created here
 * is in the planner's tree and its saves are the planner's. A mocked planner has none: it gets a mocked one, the same
 * for every call, so a test can verify the writes the code under test made.
 */
public final class Commands {

    private static final Map<GoalPlannerService, GoalCommands> MOCKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    private Commands() {
    }

    public static GoalCommands of(GoalPlannerService planner) {
        GoalCommands own = (GoalCommands) ReflectionTestUtils.getField(planner, "commands");
        if (own != null) return own;
        return MOCKED.computeIfAbsent(planner, p -> Mockito.mock(GoalCommands.class));
    }

    /** Replaces a real planner's commands with a spy over them, for a test that stubs one write; call it first. */
    public static GoalCommands spied(GoalPlannerService planner) {
        GoalCommands spy = Mockito.spy(of(planner));
        ReflectionTestUtils.setField(planner, "commands", spy);
        return spy;
    }
}
