package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalPlannerService;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * T4-MD step 4: puts the planner's current-subgoal pointer where a test needs it -- also at a goal no longer active, as
 * the stale-pointer tests do, which no validated move allows. The pointer lives in the planner's {@code GoalSelection}.
 */
public final class PlannerPointer {

    private PlannerPointer() {
    }

    public static void point(GoalPlannerService planner, String goalId) {
        ReflectionTestUtils.setField(ReflectionTestUtils.getField(planner, "current"), "currentId", goalId);
    }
}
