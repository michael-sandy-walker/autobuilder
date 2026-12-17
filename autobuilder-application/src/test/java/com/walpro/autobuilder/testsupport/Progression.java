package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalProgression;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * T4-MD step 8: the goal progression over a test's planner, one per planner, so what it keeps between calls (the
 * closure's last judged inputs, a replan in flight) holds across a test as it does in a run. Built with the planner the
 * test passes -- a spied planner included, so its stubs answer.
 */
public final class Progression {

    private static final Map<GoalPlannerService, GoalProgression> BY_PLANNER =
            Collections.synchronizedMap(new WeakHashMap<>());

    private Progression() {
    }

    public static GoalProgression of(GoalPlannerService planner) {
        return BY_PLANNER.computeIfAbsent(planner, GoalProgression::new);
    }
}
