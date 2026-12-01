package com.walpro.autobuilder.kernel;

import java.util.Map;

/** Decides how to recover exhausted work from the evidence available to the loop. */
public final class GoalExhaustionPolicy {
    private GoalExhaustionPolicy() {}

    public record Verification(boolean bankResults, boolean fulfilled, boolean rescopeResidue) {}

    public static Verification afterVerification(Map<Integer, Boolean> criteria, int exhausted, int limit) {
        if (criteria.isEmpty()) return new Verification(false, false, false);
        boolean fulfilled = GoalCriteriaPolicy.verifiesAll(criteria);
        boolean partial = criteria.containsValue(true) && criteria.containsValue(false);
        return new Verification(true, fulfilled, partial && mayReplace(exhausted, limit));
    }

    public static boolean mayReplace(int exhausted, int limit) {
        return exhausted + 1 < limit;
    }

    public static boolean retryGranted(int used, int budget) {
        return used <= budget;
    }

    public static boolean suppressAfterMerge(int suppressions, int limit) {
        return suppressions < limit;
    }

    public static boolean exhaustParent(long givenUp, long completed, int threshold) {
        return givenUp >= threshold && completed == 0;
    }

    public static int parentThreshold(int regularChildren, int minimum) {
        return Math.max(minimum, (int) Math.ceil(regularChildren * 0.51));
    }
}
