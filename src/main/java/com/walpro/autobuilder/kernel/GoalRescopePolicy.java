package com.walpro.autobuilder.kernel;

import java.util.List;

/** Determines the replacement work to propose for an exhausted goal. */
public final class GoalRescopePolicy {
    private GoalRescopePolicy() {}

    public record Replacement(String description, List<String> criteria) {}

    public static Replacement residue(String originalDescription, List<String> unmetCriteria) {
        return new Replacement("Implement the remaining unmet behaviour of: " + originalDescription, unmetCriteria);
    }

    public static List<Replacement> divide(String originalDescription, List<String> unmetCriteria) {
        List<String> distinct = unmetCriteria.stream()
                .filter(criterion -> criterion != null && !criterion.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (distinct.size() < 2) return List.of();

        return distinct.stream().map(criterion -> new Replacement(
                "Implement a single behaviour of [" + originalDescription + "]: " + criterion,
                List.of(criterion))).toList();
    }

    public static boolean retryAllowed(long priorFailures, int retryLimit) {
        return priorFailures < retryLimit;
    }
}
