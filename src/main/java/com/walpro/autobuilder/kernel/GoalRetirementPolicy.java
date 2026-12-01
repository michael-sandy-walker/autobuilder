package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.Tree;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Goal retirement, cascade, and reactivation rules expressed in terms of recorded goal facts. */
public final class GoalRetirementPolicy {
    private static final int MAX_REACTIVATION_DEPTH = 64;

    private GoalRetirementPolicy() {}

    public record Child(String id, GoalStatus status, int mergeCount, int suppressedEvictions) {}

    public sealed interface ChildChange permits Retire, Adopt {
        String goalId();
    }

    public record Retire(String goalId) implements ChildChange {}

    public record Adopt(String goalId) implements ChildChange {}

    public record Subsumption(String goalId, GoalStatus status, boolean selectNext) {}

    /** Replacement evidence authorizes retirement without the give-up cascade. */
    public static Subsumption subsume(String goalId, String activeGoalId) {
        return new Subsumption(goalId, GoalStatus.SUBSUMED, Objects.equals(goalId, activeGoalId));
    }

    public static boolean withdrawImportedGoal(GoalStatus status) {
        return status == GoalStatus.ACTIVE || status == GoalStatus.COMPLETED;
    }

    public static GoalStatus statusAfterGiveUp(boolean subgoal, boolean criteriaBanked) {
        return subgoal && criteriaBanked ? GoalStatus.SUBSUMED : GoalStatus.GIVEN_UP;
    }

    public static List<ChildChange> cascade(List<Child> children) {
        List<ChildChange> changes = new ArrayList<>();
        for (Child child : children) {
            if (child.status() != GoalStatus.ACTIVE) continue;
            if (GoalCriteriaPolicy.hasMergeEvidence(child.mergeCount(), child.suppressedEvictions())) {
                changes.add(new Adopt(child.id()));
            } else {
                changes.add(new Retire(child.id()));
            }
        }
        return List.copyOf(changes);
    }

    public static String adoptiveParent(Tree tree, String retiringParentId, String semanticParentId) {
        if (semanticParentId != null) {
            return semanticParentId.equals(retiringParentId) ? tree.rootId() : semanticParentId;
        }
        var parent = tree.goal(retiringParentId);
        String ancestorId = parent == null ? null : parent.parentId();
        if (ancestorId != null && !ancestorId.equals(retiringParentId)) {
            var ancestor = tree.goal(ancestorId);
            if (ancestor != null && ancestor.status() == GoalStatus.ACTIVE) return ancestorId;
        }
        return tree.rootId();
    }

    public static List<String> reactivationOrder(Tree tree, String goalId) {
        List<String> goals = new ArrayList<>();
        String id = goalId;
        for (int depth = 0; id != null && depth < MAX_REACTIVATION_DEPTH; depth++) {
            var goal = tree.goal(id);
            if (goal == null) break;
            if (goal.status() != GoalStatus.ACTIVE && !goals.contains(id)) goals.add(id);
            String parent = goal.parentId();
            id = parent == null || parent.isBlank() ? null : parent;
        }
        return List.copyOf(goals);
    }
}
