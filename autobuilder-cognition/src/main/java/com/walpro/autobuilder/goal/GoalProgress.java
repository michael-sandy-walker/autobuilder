package com.walpro.autobuilder.goal;

import java.util.Locale;
import java.util.Optional;

/** When a cycle's evidence may move its goal, and when a goal may close without running the agents. */
public final class GoalProgress {
    private GoalProgress() {}

    /** What keeps a cycle's evidence from moving its goal. */
    public enum Hold {
        /** T1-DX: the cycle was rolled back, so the code it judged is no longer on disk. */
        ROLLED_BACK,
        /** The cycle worked on something other than its subgoal. */
        SUBGOAL_SCOPE_MISMATCH,
        /** The cycle's change was outside the goal's scope. */
        OUT_OF_SCOPE
    }

    public static Optional<Hold> hold(boolean rolledBack, boolean subgoalScopeMismatch, boolean outOfScope) {
        if (rolledBack) return Optional.of(Hold.ROLLED_BACK);
        if (subgoalScopeMismatch) return Optional.of(Hold.SUBGOAL_SCOPE_MISMATCH);
        return outOfScope ? Optional.of(Hold.OUT_OF_SCOPE) : Optional.empty();
    }

    /**
     * T3-BL, T1-ET: a goal closes from its bank, without running the agents, when every criterion is banked, it merged
     * work (a new goal cannot close itself), and nothing below it is still active.
     */
    public static boolean closesFromBank(boolean allBanked, int merges, boolean noActiveDescendants) {
        return allBanked && merges > 0 && noActiveDescendants;
    }

    /**
     * T1-CU: a fulfilled verdict waits for its merge when the accepted change is not merged and the goal never merged
     * before, unless the cycle found the code already in place.
     */
    public static boolean awaitsMerge(boolean acceptedUnmerged, boolean alreadyInPlace, int priorMerges) {
        return acceptedUnmerged && !alreadyInPlace && priorMerges == 0;
    }

    public static String fulfillmentResolution(double confidence, String rationale) {
        return String.format(Locale.ROOT, "fulfilled (score=%.2f): %s", confidence, rationale);
    }
}
