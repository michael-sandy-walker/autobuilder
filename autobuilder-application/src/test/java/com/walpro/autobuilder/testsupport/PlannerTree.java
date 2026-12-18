package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

/**
 * T4-MD step 6: puts a goal tree into a planner as a test builds it -- the map the test keeps changing, and the root --
 * where the planner reads it: its {@code GoalTree}.
 */
public final class PlannerTree {

    private PlannerTree() {
    }

    public static void goals(GoalFixture planner, Map<String, GoalEntity> goals) {
        ReflectionTestUtils.setField(tree(planner), "goals", goals);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, GoalEntity> goals(GoalFixture planner) {
        return (Map<String, GoalEntity>) ReflectionTestUtils.getField(tree(planner), "goals");
    }

    public static void root(GoalFixture planner, String rootId) {
        ReflectionTestUtils.setField(tree(planner), "rootId", rootId);
    }

    private static Object tree(GoalFixture planner) {
        return ReflectionTestUtils.getField(planner, "tree");
    }
}
