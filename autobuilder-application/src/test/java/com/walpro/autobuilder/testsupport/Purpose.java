package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.purpose.PurposeService;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * T4-MD step 8: the project's inputs a test's planner reads -- the ones its goal commands hold, so the specification
 * is read for the planner's root. A mocked planner has none: it gets a mocked one, the same for every call, so a test
 * can stub what a reader asks.
 */
public final class Purpose {

    private static final Map<GoalPlannerService, PurposeService> MOCKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    private Purpose() {
    }

    public static PurposeService of(GoalPlannerService planner) {
        Object commands = ReflectionTestUtils.getField(planner, "commands");
        if (commands != null) {
            Object own = ReflectionTestUtils.getField(commands, "purpose");
            if (own != null) return (PurposeService) own;
        }
        return MOCKED.computeIfAbsent(planner, p -> Mockito.mock(PurposeService.class));
    }
}
