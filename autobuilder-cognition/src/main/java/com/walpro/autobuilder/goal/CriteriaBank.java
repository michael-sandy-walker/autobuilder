package com.walpro.autobuilder.goal;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The criteria bank: which of a goal's acceptance criteria were seen to hold, keyed by each criterion's 1-based
 * position in the goal's criteria. These rules compute a bank; the planner stores it.
 */
public final class CriteriaBank {
    private CriteriaBank() {}

    /** Every criterion of a goal with {@code count} criteria, banked as met. */
    public static Map<Integer, Boolean> allMet(int count) {
        Map<Integer, Boolean> bank = new LinkedHashMap<>();
        for (int position = 1; position <= count; position++) bank.put(position, true);
        return bank;
    }

    /** True when the goal has criteria and every one of them is banked as met. */
    public static boolean allBanked(int count, Map<Integer, Boolean> bank) {
        if (count == 0) return false;
        for (int position = 1; position <= count; position++) {
            if (!Boolean.TRUE.equals(bank.get(position))) return false;
        }
        return true;
    }

    /** The bank with {@code added} banked as met, each at its position in {@code stored} (T4-EG). */
    public static Map<Integer, Boolean> withMet(List<String> stored, List<String> added, Map<Integer, Boolean> bank) {
        Map<Integer, Boolean> updated = new HashMap<>(bank);
        for (String criterion : added) {
            int at = stored.indexOf(criterion);
            if (at >= 0) updated.put(at + 1, true);
        }
        return updated;
    }

    /** The bank with the criteria in {@code refused} banked as not met. */
    public static Map<Integer, Boolean> withRefused(List<String> criteria, List<String> refused, Map<Integer, Boolean> bank) {
        Map<Integer, Boolean> updated = new HashMap<>(bank);
        for (int position = 1; position <= criteria.size(); position++) {
            if (refused.contains(criteria.get(position - 1))) updated.put(position, false);
        }
        return updated;
    }

    /**
     * T4-CU: the bank left after a refutation naming {@code refuted}: their reads dropped, the rest kept. Empty when
     * the refutation cannot be placed (it names nothing, or a criterion the goal no longer declares), so every read
     * must go: trusting a read inside a refuted claim is how false completions happen.
     */
    public static Optional<Map<Integer, Boolean>> afterRefutation(List<String> declared, List<String> refuted,
                                                                  Map<Integer, Boolean> bank) {
        if (refuted == null || refuted.isEmpty() || declared.isEmpty()) return Optional.empty();
        Set<Integer> drop = new LinkedHashSet<>();
        for (String criterion : refuted) {
            if (criterion == null) continue;
            int at = declared.indexOf(criterion);
            if (at < 0) return Optional.empty();
            drop.add(at + 1);
        }
        Map<Integer, Boolean> kept = new LinkedHashMap<>();
        bank.forEach((position, met) -> {
            if (!drop.contains(position)) kept.put(position, met);
        });
        return Optional.of(kept);
    }
}
