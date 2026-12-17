package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalPlannerService;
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

    public static void goals(GoalPlannerService planner, Map<String, GoalEntity> goals) {
        ReflectionTestUtils.setField(tree(planner), "goals", goals);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, GoalEntity> goals(GoalPlannerService planner) {
        return (Map<String, GoalEntity>) ReflectionTestUtils.getField(tree(planner), "goals");
    }

    public static void root(GoalPlannerService planner, String rootId) {
        ReflectionTestUtils.setField(tree(planner), "rootId", rootId);
    }

    private static Object tree(GoalPlannerService planner) {
        return ReflectionTestUtils.getField(planner, "tree");
    }

    /**
     * T4-MD step 6: the tree a reader is given in place of the planner it used to read through -- a real or spied
     * planner's own tree, or, for a mocked planner, a tree whose reads answer what the planner mock was stubbed to.
     */
    public static com.walpro.autobuilder.goal.GoalTree readsOf(GoalPlannerService planner) {
        if (planner == null) return null;
        var details = org.mockito.Mockito.mockingDetails(planner);
        if (!details.isMock() || details.isSpy()) return (com.walpro.autobuilder.goal.GoalTree) tree(planner);
        return org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalTree.class, invocation -> {
            var read = GoalPlannerService.class.getMethod(invocation.getMethod().getName(),
                    invocation.getMethod().getParameterTypes());
            return read.invoke(planner, invocation.getArguments());
        });
    }
}
