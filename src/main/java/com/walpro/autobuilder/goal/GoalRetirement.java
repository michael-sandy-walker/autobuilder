package com.walpro.autobuilder.goal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
/**
 * Rules for giving up goals: what happens to the children of a given-up goal, where a kept child goes, which closed
 * goals a reactivation reopens, and when a parent's children have failed often enough to give the parent up.
 */
public final class GoalRetirement {
    /** A goal tree deeper than this is treated as a cycle when walking up. */
    private static final int MAX_DEPTH = 64;

    private GoalRetirement() {}

    /**
     * T1-CA, T1-EJ: an active child of a given-up goal that merged work, with no merge of it suppressed since, keeps
     * that work: it is re-parented rather than given up with its parent.
     */
    public static boolean keepsMergedWork(int mergeCount, int postponedGiveUps) {
        return mergeCount > 0 && postponedGiveUps == 0;
    }

    /**
     * T1-EK, T4-AJ: the new parent of a kept child. A goal the reviewer matched it with comes first; otherwise the
     * given-up goal's own parent while that is active; otherwise the root. Never the given-up goal itself.
     */
    public static String adoptiveParent(String reviewerMatch, GoalEntity givenUpParent, Map<String, GoalEntity> goals,
                                        String rootId) {
        String target = reviewerMatch != null ? reviewerMatch : rootId;
        String givenUpId = givenUpParent == null ? null : givenUpParent.getId();
        if (reviewerMatch == null && givenUpParent != null) {
            String grandparentId = givenUpParent.getParentId();
            GoalEntity grandparent = grandparentId == null ? null : goals.get(grandparentId);
            if (grandparent != null && !grandparentId.equals(givenUpId) && grandparent.getStatus() == GoalStatus.ACTIVE) {
                target = grandparentId;
            }
        }
        return target == null || target.equals(givenUpId) ? rootId : target;
    }

    /**
     * The goals a reactivation of {@code goalId} reopens: it and every closed goal above it, nearest first, so the
     * reactivated goal is reachable again. With a journal, the kernel itself reopens the fulfilled ones that required
     * it; the planner's request for those is then already reflected and only mirrors the journal.
     */
    public static List<String> reopenedByReactivating(String goalId, Map<String, GoalEntity> goals) {
        List<String> reopened = new ArrayList<>();
        GoalEntity cursor = goals.get(goalId);
        for (int depth = 0; cursor != null && depth < MAX_DEPTH; depth++) {
            if (cursor.getStatus() != GoalStatus.ACTIVE) reopened.add(cursor.getId());
            String parentId = cursor.getParentId();
            cursor = parentId == null || parentId.isBlank() ? null : goals.get(parentId);
        }
        return reopened;
    }

    /** T2-AL: a strict majority of a parent's regular children, and at least {@code minimum} of them. */
    public static int exhaustionThreshold(int regularChildren, int minimum) {
        return Math.max(minimum, (int) Math.ceil(regularChildren * 0.51));
    }

    /** T2-AL: a parent is exhausted when at least the threshold of its regular children were given up and none completed. */
    public static boolean parentExhausted(long givenUp, long completed, int threshold) {
        return givenUp >= threshold && completed == 0;
    }
}
