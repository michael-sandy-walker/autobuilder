package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Selects work after completion against the current goal tree. */
public final class GoalPromotionPolicy {
    private GoalPromotionPolicy() {}

    public record Goal(String id, String parentId, GoalStatus status, boolean plannedOnce) {}

    /**
     * Children are in work order. The application supplies current admission decisions.
     * Selection after planning must see the updated tree.
     */
    public interface Tree {
        String rootId();
        Goal goal(String id);
        List<Goal> children(String id);
        Set<String> heldLeaves();
    }

    /** A branch can advance immediately or request planning under its parent before falling back. */
    public record NextWork(String nextGoalId, String planUnderGoalId) {}

    public static NextWork afterCompletion(Tree tree, String completedId) {
        String next = nextInBranch(tree, completedId);
        if (next != null) return new NextWork(next, null);

        Goal completed = tree.goal(completedId);
        String parentId = completed == null ? null : completed.parentId();
        return new NextWork(null, parentId != null && canPlan(tree, parentId) ? parentId : null);
    }

    public static String selectAfterRetirement(Tree tree, String retiredGoalId) {
        String next = nextInBranch(tree, retiredGoalId);
        return next != null ? next : firstActiveLeaf(tree, tree.rootId());
    }

    public static boolean hasActiveDescendants(Tree tree, String goalId) {
        return goalId != null && tree.children(goalId).stream()
                .anyMatch(child -> active(child) || hasActiveDescendants(tree, child.id()));
    }

    public static boolean shouldReplaceAfterPruning(GoalStatus status) {
        return status == GoalStatus.GIVEN_UP || status == GoalStatus.SUBSUMED;
    }

    /** Planner pruning retains its explicit ordered fallback, independent of automatic admission. */
    public static java.util.Optional<String> firstAfterPruning(List<String> remaining) {
        return remaining.stream().findFirst();
    }

    public static String selectNext(Tree tree, NextWork work, String plannedUnderGoalId) {
        String next = plannedUnderGoalId == null ? work.nextGoalId() : nextInBranch(tree, plannedUnderGoalId);
        return next != null ? next : firstActiveLeaf(tree, tree.rootId());
    }

    public static String nextInBranch(Tree tree, String fromId) {
        String childId = fromId;
        while (childId != null) {
            Goal child = tree.goal(childId);
            String parentId = child == null ? null : child.parentId();
            if (parentId == null) break;

            Goal parent = tree.goal(parentId);
            if (parent != null && !parentId.equals(tree.rootId())) {
                List<Goal> children = tree.children(parentId);
                if (parent.status() == GoalStatus.ACTIVE
                        && children.stream().noneMatch(GoalPromotionPolicy::active)) {
                    return parentId;
                }
                boolean passed = false;
                for (Goal sibling : children) {
                    if (sibling.id().equals(childId)) {
                        passed = true;
                    } else if (passed && active(sibling)) {
                        String leaf = firstActiveLeaf(tree, sibling.id());
                        if (leaf != null) return leaf;
                        if (!tree.heldLeaves().contains(sibling.id())) return sibling.id();
                    }
                }
            }
            childId = parentId;
        }
        return null;
    }

    public static String firstActiveLeaf(Tree tree, String parentId) {
        return firstActiveLeaf(tree, parentId, tree.heldLeaves());
    }

    private static String firstActiveLeaf(Tree tree, String parentId, Set<String> held) {
        if (parentId == null || tree.goal(parentId) == null) return null;
        for (Goal child : tree.children(parentId)) {
            if (!active(child)) continue;
            String deeper = firstActiveLeaf(tree, child.id(), held);
            if (deeper != null) return deeper;
            if (!held.contains(child.id())) return child.id();
        }
        return null;
    }

    private static boolean canPlan(Tree tree, String parentId) {
        while (parentId != null) {
            Goal parent = tree.goal(parentId);
            if (parent == null) break;
            if (tree.children(parentId).stream().anyMatch(GoalPromotionPolicy::active)
                    || parent.plannedOnce()) return false;
            if (Objects.equals(parentId, tree.rootId())) return true;
            parentId = parent.parentId();
        }
        return true;
    }

    public record PointerRepair(String previousGoalId, String nextGoalId, String reason) {}

    public static PointerRepair repairPointer(Tree tree, String currentId) {
        if (currentId == null) return null;
        Goal current = tree.goal(currentId);
        if (current != null && active(current)) return null;

        String reason = current == null ? "missing" : current.status().name().toLowerCase(java.util.Locale.ROOT);
        String next = tree.rootId() == null ? null : firstActiveLeaf(tree, tree.rootId());
        return new PointerRepair(currentId, next, reason);
    }

    public enum Activation {
        MISSING, WRONG_TYPE, INACTIVE, ALREADY_CURRENT, SELECT
    }

    public static Activation activation(String goalId, boolean exists, boolean subgoal,
                                        GoalStatus status, String currentGoalId) {
        if (!exists) return Activation.MISSING;
        if (!subgoal) return Activation.WRONG_TYPE;
        if (status != GoalStatus.ACTIVE) return Activation.INACTIVE;
        return Objects.equals(goalId, currentGoalId) ? Activation.ALREADY_CURRENT : Activation.SELECT;
    }

    /** Active leaves are supplied oldest first. An active current leaf has the first slot. */
    public static Set<String> heldLeaves(List<String> leaves, String currentGoalId, int cap) {
        if (cap <= 0 || leaves.size() <= cap) return Set.of();

        Set<String> admitted = new LinkedHashSet<>();
        if (currentGoalId != null && leaves.contains(currentGoalId)) admitted.add(currentGoalId);
        for (String id : leaves) {
            if (admitted.size() >= cap) break;
            admitted.add(id);
        }
        Set<String> held = new HashSet<>(leaves);
        held.removeAll(admitted);
        return held;
    }

    public static String selectManually(String goalId, GoalStatus status, boolean subgoal) {
        if (status == null) throw new IllegalArgumentException("No such goal: " + goalId);
        if (status != GoalStatus.ACTIVE) {
            throw new IllegalStateException("Cannot activate non-active goal: " + goalId + " (status=" + status + ")");
        }
        if (!subgoal) throw new IllegalArgumentException("Current subgoal must be a SUBGOAL: " + goalId);
        return goalId;
    }

    /** A recorded null can mean exhausted; a missing legacy pointer requires a tree search. */
    public static String restorePointer(Tree tree, String recordedId, boolean recordedNullIsAuthoritative) {
        if (recordedId == null && recordedNullIsAuthoritative) return null;
        Goal recorded = recordedId == null ? null : tree.goal(recordedId);
        return recorded != null && active(recorded) ? recordedId : firstActiveLeaf(tree, tree.rootId());
    }

    public static String recoverPointer(List<String> remaining, Set<String> held) {
        return remaining.stream().filter(id -> !held.contains(id)).findFirst().orElse(remaining.getFirst());
    }

    private static boolean active(Goal goal) {
        return goal.status() == GoalStatus.ACTIVE;
    }
}
