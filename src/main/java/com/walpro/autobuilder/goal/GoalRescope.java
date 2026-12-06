package com.walpro.autobuilder.goal;

import java.util.List;

/** The replacement work proposed for a goal that was exhausted with some criteria still unmet. */
public final class GoalRescope {
    private GoalRescope() {}

    /** T4-BP-4: one goal carrying the unmet criteria of {@code original}. */
    public static String residueDescription(String original) {
        return "Implement the remaining unmet behaviour of: " + original;
    }

    /**
     * T2-EJ: the distinct unmet criteria to divide into one goal each, or none when fewer than two remain (a single
     * criterion has nothing to split).
     */
    public static List<String> criteriaToDivide(List<String> unmet) {
        List<String> distinct = unmet.stream().filter(c -> c != null && !c.isBlank()).map(String::trim).distinct().toList();
        return distinct.size() < 2 ? List.of() : distinct;
    }

    public static String dividedDescription(String original, String criterion) {
        return "Implement a single behaviour of [" + original + "]: " + criterion;
    }
}
