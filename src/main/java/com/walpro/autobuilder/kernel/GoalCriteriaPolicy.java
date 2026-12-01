package com.walpro.autobuilder.kernel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Computes criteria-bank writes for fulfillment and refuted claims. */
public final class GoalCriteriaPolicy {
    private GoalCriteriaPolicy() {}

    public record EvaluationWrite(String goalId, Map<Integer, Boolean> bank, Map<Integer, Integer> failStreak) {}

    public static Optional<EvaluationWrite> evaluationWrite(
            String goalId, boolean rolledBack, Map<Integer, Boolean> bank, Map<Integer, Integer> failStreak) {
        if (rolledBack || goalId == null || (bank == null && failStreak == null)) return Optional.empty();
        return Optional.of(new EvaluationWrite(goalId,
                bank == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(bank)),
                failStreak == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(failStreak))));
    }

    public static Map<Integer, Boolean> confirmImportedCriteria(
            List<String> stored, List<String> added, Map<Integer, Boolean> bank) {
        Map<Integer, Boolean> updated = new HashMap<>(bank);
        for (String criterion : added) {
            int index = stored.indexOf(criterion);
            if (index >= 0) updated.put(index + 1, true);
        }
        return updated;
    }

    public static Map<Integer, Boolean> refuteCriteria(
            List<String> declared, List<String> refuted, Map<Integer, Boolean> bank) {
        Map<Integer, Boolean> updated = new HashMap<>(bank);
        for (int position = 1; position <= declared.size(); position++) {
            if (refuted.contains(declared.get(position - 1))) updated.put(position, false);
        }
        return updated;
    }

    public static boolean validPosition(int position, List<String> criteria) {
        return position >= 1 && position <= criteria.size();
    }

    public record CriterionEvidence(Map<Integer, Boolean> bank, Map<Integer, Integer> failStreak) {}

    public static CriterionEvidence markMet(int position, Map<Integer, Boolean> bank, Map<Integer, Integer> streak) {
        Map<Integer, Boolean> updatedBank = new LinkedHashMap<>(bank);
        updatedBank.put(position, true);
        Map<Integer, Integer> updatedStreak = new LinkedHashMap<>(streak);
        updatedStreak.remove(position);
        return new CriterionEvidence(updatedBank, updatedStreak);
    }

    public record Removal(List<String> criteria, CriterionEvidence evidence) {}

    public static Removal removeCriterion(List<String> criteria, int position) {
        List<String> remaining = new ArrayList<>(criteria);
        remaining.remove(position - 1);
        return new Removal(remaining, new CriterionEvidence(Map.of(), Map.of()));
    }

    public static List<String> replaceCriterion(List<String> criteria, int position, String text) {
        List<String> updated = new ArrayList<>(criteria);
        updated.set(position - 1, text.trim());
        return updated;
    }

    public static List<String> appendCriterion(List<String> criteria, String text) {
        List<String> updated = new ArrayList<>(criteria);
        updated.add(text.trim());
        return updated;
    }

    public static boolean verifiesAll(Map<Integer, Boolean> criteria) {
        return !criteria.isEmpty() && criteria.values().stream().allMatch(Boolean::booleanValue);
    }

    public static boolean allBanked(int criterionCount, Map<Integer, Boolean> bank) {
        if (criterionCount == 0) return false;
        for (int position = 1; position <= criterionCount; position++) {
            if (!Boolean.TRUE.equals(bank.get(position))) return false;
        }
        return true;
    }

    public static boolean hasMergeEvidence(int mergeCount, int suppressedEvictions) {
        return mergeCount > 0 && suppressedEvictions == 0;
    }

    public static Map<Integer, Boolean> fulfilledCriteria(int criterionCount) {
        Map<Integer, Boolean> bank = new LinkedHashMap<>();
        for (int position = 1; position <= criterionCount; position++) bank.put(position, true);
        return bank;
    }

    public sealed interface CriteriaChange permits ClearBank, ReplaceBank {}

    public record ClearBank() implements CriteriaChange {}

    public record ReplaceBank(Map<Integer, Boolean> remaining) implements CriteriaChange {
        public ReplaceBank {
            remaining = Collections.unmodifiableMap(new LinkedHashMap<>(remaining));
        }
    }

    public static CriteriaChange afterRefutation(
            List<String> declared, Map<Integer, Boolean> bank, List<String> refuted) {
        if (refuted == null || refuted.isEmpty() || declared.isEmpty()) return new ClearBank();

        Map<Integer, Boolean> remaining = new LinkedHashMap<>(bank);
        for (String criterion : refuted) {
            if (criterion == null) continue;
            int index = declared.indexOf(criterion);
            if (index < 0) return new ClearBank();
            remaining.remove(index + 1);
        }
        return new ReplaceBank(remaining);
    }
}
