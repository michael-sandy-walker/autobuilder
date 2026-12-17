package com.walpro.autobuilder.goal;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * T4-MD step 5: the criteria ledger -- which of a goal's acceptance criteria were seen to hold (the bank) and how often
 * each failed in a row (the fail streaks), keyed by each criterion's 1-based position in the goal's criteria. It owns
 * the stored form (the goal's working state, under {@link #RESULTS} and {@link #FAIL_STREAKS}: string keys, for JSON)
 * and the rules over it; the planner finds the goal and saves it. Evidence attributed to the revision it was observed
 * on is T4-MK's knowledge model; until then the ledger keeps today's form.
 */
public final class CriteriaLedger {
    private CriteriaLedger() {}

    /** The working-state key of the bank: 1-based position -> met. */
    public static final String RESULTS = "criteriaPassStatus";
    /** The working-state key of the fail streaks: 1-based position -> consecutive failed reads. */
    public static final String FAIL_STREAKS = "criteriaFailStreak";

    /** The goal's bank as recorded; empty when none (or no goal). */
    public static Map<Integer, Boolean> results(com.walpro.autobuilder.run.goal.GoalView goal) {
        Map<Integer, Boolean> result = new HashMap<>();
        if (goal == null || goal.getMetadata() == null) return result;
        if (!(goal.getMetadata().get(RESULTS) instanceof Map<?, ?> raw)) return result;
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            Integer position = position(entry.getKey());
            if (position != null && entry.getValue() instanceof Boolean met) result.put(position, met);
        }
        return result;
    }

    /** Records {@code bank} as the goal's results, replacing what was there. */
    public static void record(com.walpro.autobuilder.run.goal.GoalEntity goal, Map<Integer, Boolean> bank) {
        Map<String, Boolean> stored = new LinkedHashMap<>();
        bank.forEach((position, met) -> stored.put(String.valueOf(position), met));
        goal.getMetadata().put(RESULTS, stored);
    }

    /** Forgets the goal's results; true when there were any. */
    public static boolean forget(com.walpro.autobuilder.run.goal.GoalEntity goal) {
        return goal.getMetadata().remove(RESULTS) != null;
    }

    /** The goal's fail streaks as recorded; empty when none. */
    public static Map<Integer, Integer> failStreaks(com.walpro.autobuilder.run.goal.GoalView goal) {
        Map<Integer, Integer> result = new HashMap<>();
        if (goal == null || goal.getMetadata() == null) return result;
        if (!(goal.getMetadata().get(FAIL_STREAKS) instanceof Map<?, ?> raw)) return result;
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            Integer position = position(entry.getKey());
            if (position != null && entry.getValue() instanceof Number n) result.put(position, n.intValue());
        }
        return result;
    }

    /** Records {@code streaks} as the goal's fail streaks, replacing what was there. */
    public static void recordFailStreaks(com.walpro.autobuilder.run.goal.GoalEntity goal, Map<Integer, Integer> streaks) {
        Map<String, Integer> stored = new LinkedHashMap<>();
        streaks.forEach((position, n) -> stored.put(String.valueOf(position), n));
        goal.getMetadata().put(FAIL_STREAKS, stored);
    }

    /** True when the goal declares criteria and every one of them is banked as met (T3-BL). */
    public static boolean allBanked(com.walpro.autobuilder.run.goal.GoalView goal) {
        return goal != null && allBanked(goal.getAcceptanceCriteria().size(), results(goal));
    }

    /**
     * T2-BW: the unmet criteria that earn retry budget, at least 1. Only a criterion the specification states counts
     * (run 19: a goal of invented requirements burned the endgame) -- except on an item a closure gate raised, whose
     * criteria are stamped authored yet are the gate's requirement (T4-CQ: such an item was given a budget of zero).
     */
    public static int unmetForRetryBudget(com.walpro.autobuilder.run.goal.GoalView goal) {
        if (goal == null || goal.getAcceptanceCriteria().isEmpty()) return 1;
        Map<Integer, Boolean> bank = results(goal);
        boolean gateItem = com.walpro.autobuilder.run.build.BlockerTypes.originatingGate(goal) != null;
        int unmet = 0;
        for (int i = 1; i <= goal.getAcceptanceCriteria().size(); i++) {
            if (!Boolean.TRUE.equals(bank.get(i)) && (gateItem || !CriteriaBinding.isAuthored(goal, i))) unmet++;
        }
        return unmet;
    }

    private static Integer position(Object key) {
        try {
            return Integer.parseInt(String.valueOf(key));
        } catch (NumberFormatException e) {
            return null;
        }
    }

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
