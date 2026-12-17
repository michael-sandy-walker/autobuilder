package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;

import java.util.List;
import java.util.Set;

/**
 * T4-MD step 4: which subgoal the loop works on -- the one pointer -- and how it moves, in the order a
 * {@link NextGoalSelection} reads from the tree. It never changes a goal and never closes one. Every move of the pointer
 * is one of its named moves, so where the loop goes next is decided here and nowhere else. What a move sets off
 * (attempt ids, writing the pointer to the goal stack and the graph) is the caller's, as before.
 *
 * <p>Each move is given the order as the caller reads the tree at that moment, rather than reading the planner's fields
 * itself: a helper that reaches into the planner reads the original when a test spies on it (refactoring notes,
 * 2026-12-13).
 */
final class GoalSelection {

    /** The subgoal being worked on; null when none is (the root alone, or nothing left). */
    private String currentId;

    /** The current subgoal's id; null when none. */
    String id() {
        return currentId;
    }

    /** Points at {@code goalId} -- a subgoal the caller chose; null when nothing is current. */
    void point(String goalId) {
        currentId = goalId;
    }

    /** Whether the pointer names a goal that is no longer ACTIVE, or one the tree does not hold. */
    boolean isStale(NextGoalSelection order) {
        return currentId != null && !order.isActive(currentId);
    }

    /** Points at the first ACTIVE leaf under the root (null when none) and returns it. */
    String toFirstActiveLeaf(NextGoalSelection order) {
        currentId = order.firstActiveLeaf();
        return currentId;
    }

    /**
     * Moves on from a goal that finished, was given up or retired: to what follows it in the order, else to the first
     * ACTIVE leaf under the root; null when nothing is left. Returns where the pointer went.
     */
    String moveOnFrom(String finishedId, NextGoalSelection order) {
        String next = order.nextAfter(finishedId);
        currentId = next != null ? next : order.firstActiveLeaf();
        return currentId;
    }

    /**
     * T1-DB: with nothing current, active work left -- a replacement under a given-up parent included -- becomes
     * current, an admitted one first (T2-EI). Returns it, or null when nothing is left (the caller decides the root).
     */
    String recoverWhenNone(List<GoalEntity> remaining, NextGoalSelection order) {
        if (currentId != null || remaining.isEmpty()) return null;
        Set<String> held = order.heldByAdmission();
        currentId = remaining.stream().map(GoalEntity::getId).filter(id -> !held.contains(id)).findFirst()
                .orElse(remaining.get(0).getId());
        return currentId;
    }

    /** A move of the pointer: from where, to where, and why. */
    record Move(String from, String to, String reason) {
    }

    /**
     * T1-EL: a pointer at a goal that is no longer ACTIVE (completed, given up, gone) moves to the first ACTIVE leaf.
     * Null when the pointer was healthy or unset.
     */
    Move repairIfStale(NextGoalSelection order) {
        if (!isStale(order)) return null;
        String from = currentId;
        GoalEntity was = order.goal(from);
        String reason = was == null ? "missing"
                : was.getStatus() == GoalStatus.COMPLETED ? "completed"
                : was.getStatus() == GoalStatus.GIVEN_UP ? "given_up"
                : was.getStatus().name().toLowerCase();
        return new Move(from, toFirstActiveLeaf(order), reason);
    }
}
