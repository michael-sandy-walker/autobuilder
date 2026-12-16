package com.walpro.autobuilder.run.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A goal's definition as it was stored before 2026-12-16: as keys in its metadata map. GoalStack files, the graph's
 * goal records, an imported project's tree and test fixtures still hold that form; a goal loaded from one takes the
 * keys into its typed fields ({@link GoalEntity#setMetadata}). The graph store also writes the form (it is a view the
 * goal tree replaces, T4-MD step 6).
 */
public final class LegacyGoalDefinition {
    private LegacyGoalDefinition() {}

    public static final String CRITERIA = "acceptanceCriteria";
    public static final String ORIGIN = "subgoalOrigin";
    public static final String INPUT_ID = "inputId";
    public static final String SOURCE_GOAL_ID = "sourceGoalId";
    public static final String EARNED_BY = "earnedBy";
    public static final String PLAN_RATIONALE = "planRationale";
    public static final String UNDEFINED_SYMBOLS = "undefinedSymbols";
    public static final String CRITERIA_BINDING = "criteriaBinding";
    public static final String ORIGINATING_GATE = "originatingGate";
    public static final String CLAIM = "bootClaim";
    public static final String CLAIMED_CRITERIA = "bootClaimCriteria";
    public static final String BLOCKER_TYPE = "blockerType";
    public static final String INTENT_CHECK = "intentCheckItem";
    public static final String SUBSUMPTION_REASON = "subsumptionReason";
    public static final String LET_GO = "letGoWithObjectiveMet";

    private static final Set<String> KEYS = Set.of(CRITERIA, ORIGIN, INPUT_ID, SOURCE_GOAL_ID, EARNED_BY, PLAN_RATIONALE,
            UNDEFINED_SYMBOLS, CRITERIA_BINDING, ORIGINATING_GATE, CLAIM, CLAIMED_CRITERIA, BLOCKER_TYPE, INTENT_CHECK,
            SUBSUMPTION_REASON, LET_GO);

    private static final Set<String> PLANNING_KEYS = Set.of(INPUT_ID, SOURCE_GOAL_ID, EARNED_BY, PLAN_RATIONALE,
            UNDEFINED_SYMBOLS, CRITERIA_BINDING, ORIGINATING_GATE, CLAIM, CLAIMED_CRITERIA, BLOCKER_TYPE, INTENT_CHECK,
            SUBSUMPTION_REASON, LET_GO);

    public static boolean isDefinitionKey(String key) {
        return KEYS.contains(key);
    }

    /** Puts the definition keys of {@code stored} onto the goal's typed fields; a field with no key is left. */
    static void takeInto(Map<String, ?> stored, GoalEntity goal) {
        if (stored.containsKey(CRITERIA)) goal.setAcceptanceCriteria(texts(stored, CRITERIA));
        if (stored.containsKey(ORIGIN)) goal.setOrigin(origin(text(stored, ORIGIN)));
        if (stored.keySet().stream().anyMatch(PLANNING_KEYS::contains)) goal.setPlanning(planning(stored));
    }

    /**
     * For fixtures written in the stored form: sets one definition entry of {@code goal} as {@code storedKey} meant
     * it (a null value removes it). Production code changes a definition through {@code GoalCommands}, after the
     * journal admits it; the bytecode rules refuse a production caller of this method.
     */
    public static void put(GoalEntity goal, String storedKey, Object value) {
        if (!isDefinitionKey(storedKey)) throw new IllegalArgumentException(storedKey + " is not a definition key");
        var stored = new java.util.HashMap<String, Object>();
        withDefinition(goal).forEach((key, v) -> { if (isDefinitionKey(key)) stored.put(key, v); });
        if (value == null) stored.remove(storedKey);
        else stored.put(storedKey, value);
        goal.setAcceptanceCriteria(texts(stored, CRITERIA));
        goal.setOrigin(origin(text(stored, ORIGIN)));
        goal.setPlanning(planning(stored));
    }

    private static SubgoalOrigin origin(String stored) {
        if (stored == null) return null;
        return "extra".equalsIgnoreCase(stored) ? SubgoalOrigin.EXTRA : SubgoalOrigin.REQUIRED;
    }

    private static GoalPlanning planning(Map<String, ?> m) {
        GoalPlanning.WorkItem workItem = new GoalPlanning.WorkItem(text(m, ORIGINATING_GATE), text(m, CLAIM),
                texts(m, CLAIMED_CRITERIA), text(m, BLOCKER_TYPE), "true".equals(text(m, INTENT_CHECK)));
        String symbols = text(m, UNDEFINED_SYMBOLS);
        var binding = new LinkedHashMap<String, String>();
        if (m.get(CRITERIA_BINDING) instanceof Map<?, ?> stored) {
            stored.forEach((k, v) -> { if (k != null && v != null) binding.put(k.toString(), v.toString()); });
        }
        return new GoalPlanning(text(m, INPUT_ID), text(m, SOURCE_GOAL_ID), text(m, EARNED_BY), text(m, PLAN_RATIONALE),
                symbols == null || symbols.isBlank() ? List.of() : List.of(symbols.split(",")), binding, workItem,
                text(m, SUBSUMPTION_REASON), Boolean.TRUE.equals(m.get(LET_GO)) || "true".equals(text(m, LET_GO)));
    }

    /** The goal's working state with its definition added under the keys it was stored under. */
    public static Map<String, Object> withDefinition(GoalView goal) {
        var out = new LinkedHashMap<String, Object>();
        if (goal.getMetadata() != null) goal.getMetadata().forEach(out::put);
        if (!goal.getAcceptanceCriteria().isEmpty()) out.put(CRITERIA, new ArrayList<>(goal.getAcceptanceCriteria()));
        if (goal.getOrigin() != null) out.put(ORIGIN, goal.getOrigin() == SubgoalOrigin.EXTRA ? "extra" : "required");
        var planning = goal.getPlanning();
        put(out, INPUT_ID, planning.inputId());
        put(out, SOURCE_GOAL_ID, planning.sourceGoalId());
        put(out, EARNED_BY, planning.earnedBy());
        put(out, PLAN_RATIONALE, planning.rationale());
        if (!planning.undefinedSymbols().isEmpty()) out.put(UNDEFINED_SYMBOLS, String.join(",", planning.undefinedSymbols()));
        if (!planning.criteriaBinding().isEmpty()) out.put(CRITERIA_BINDING, new LinkedHashMap<>(planning.criteriaBinding()));
        var item = planning.workItem();
        if (item != null) {
            put(out, ORIGINATING_GATE, item.originatingGate());
            put(out, CLAIM, item.claim());
            if (!item.claimedCriteria().isEmpty()) out.put(CLAIMED_CRITERIA, new ArrayList<>(item.claimedCriteria()));
            put(out, BLOCKER_TYPE, item.blockerType());
            if (item.intentCheck()) out.put(INTENT_CHECK, "true");
        }
        put(out, SUBSUMPTION_REASON, planning.subsumptionReason());
        if (planning.letGoWithObjectiveMet()) out.put(LET_GO, Boolean.TRUE);
        return out;
    }

    /**
     * A goal tree as read from a GoalStack file, with each goal's definition in its metadata under the keys above --
     * the form the tools that read stored trees as JSON (project merges, run digests) work in. A tree already in that
     * form is returned as it is. Changes {@code tree} in place.
     */
    public static com.fasterxml.jackson.databind.JsonNode asLegacyTree(com.fasterxml.jackson.databind.JsonNode tree) {
        if (tree instanceof com.fasterxml.jackson.databind.node.ObjectNode goal) {
            if (goal.has("id")) toLegacyForm(goal);
            goal.fields().forEachRemaining(field -> {
                if (!field.getKey().equals("metadata")) asLegacyTree(field.getValue());
            });
        } else if (tree != null && tree.isArray()) {
            tree.forEach(LegacyGoalDefinition::asLegacyTree);
        }
        return tree;
    }

    private static void toLegacyForm(com.fasterxml.jackson.databind.node.ObjectNode goal) {
        var criteria = goal.remove("acceptanceCriteria");
        var origin = goal.remove("origin");
        var planning = goal.remove("planning");
        if (criteria == null && origin == null && planning == null) return;
        var meta = goal.get("metadata") instanceof com.fasterxml.jackson.databind.node.ObjectNode existing
                ? existing : goal.putObject("metadata");
        if (criteria != null && criteria.isArray() && !criteria.isEmpty()) meta.set(CRITERIA, criteria);
        if (origin != null && origin.isTextual()) meta.put(ORIGIN, origin.asText().toLowerCase(java.util.Locale.ROOT));
        if (planning == null || !planning.isObject()) return;
        text(meta, INPUT_ID, planning.path("inputId"));
        text(meta, SOURCE_GOAL_ID, planning.path("sourceGoalId"));
        text(meta, EARNED_BY, planning.path("earnedBy"));
        text(meta, PLAN_RATIONALE, planning.path("rationale"));
        var symbols = new ArrayList<String>();
        planning.path("undefinedSymbols").forEach(symbol -> symbols.add(symbol.asText()));
        if (!symbols.isEmpty()) meta.put(UNDEFINED_SYMBOLS, String.join(",", symbols));
        if (planning.path("criteriaBinding").isObject() && !planning.path("criteriaBinding").isEmpty()) {
            meta.set(CRITERIA_BINDING, planning.get("criteriaBinding"));
        }
        var item = planning.path("workItem");
        if (item.isObject()) {
            text(meta, ORIGINATING_GATE, item.path("originatingGate"));
            text(meta, CLAIM, item.path("claim"));
            if (item.path("claimedCriteria").isArray() && !item.path("claimedCriteria").isEmpty()) {
                meta.set(CLAIMED_CRITERIA, item.get("claimedCriteria"));
            }
            text(meta, BLOCKER_TYPE, item.path("blockerType"));
            if (item.path("intentCheck").asBoolean(false)) meta.put(INTENT_CHECK, "true");
        }
        text(meta, SUBSUMPTION_REASON, planning.path("subsumptionReason"));
        if (planning.path("letGoWithObjectiveMet").asBoolean(false)) meta.put(LET_GO, true);
    }

    private static void text(com.fasterxml.jackson.databind.node.ObjectNode meta, String key,
                             com.fasterxml.jackson.databind.JsonNode value) {
        if (value.isTextual()) meta.put(key, value.asText());
    }

    private static void put(Map<String, Object> out, String key, String value) {
        if (value != null) out.put(key, value);
    }

    private static String text(Map<String, ?> m, String key) {
        Object value = m.get(key);
        return value == null ? null : value.toString();
    }

    private static List<String> texts(Map<String, ?> m, String key) {
        return m.get(key) instanceof Collection<?> values
                ? values.stream().filter(Objects::nonNull).map(Object::toString).toList() : List.of();
    }
}
