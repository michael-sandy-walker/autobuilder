package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.kernel.domain.ScopedId;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalStatus;
/**
 * Translates between the planner's {@link GoalEntity} and the kernel's {@link Goal}. It exists while the planner keeps
 * its own goal records; the journal identifies a planner goal by its id, scoped to the project.
 */
public final class GoalEntityMapping {
    private GoalEntityMapping() {}

    public static GoalId goalId(UUID project, String source) {
        return new GoalId(ScopedId.of(project, "goal", source));
    }

    /** The goal without criteria, in the planner's status. */
    public static Goal goal(UUID project, GoalView entry) {
        var parent = Optional.ofNullable(entry.getParentId()).map(value -> goalId(project, value));
        var status = switch (entry.getStatus()) {
            case ACTIVE -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE;
            case COMPLETED -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED;
            case GIVEN_UP -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED;
            case SUBSUMED -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED;
        };
        return new Goal(goalId(project, entry.getId()), parent, specification(entry.getDescription()), List.of(), List.of(), status);
    }

    public static GoalSpecification specification(String description) {
        return new GoalSpecification("Legacy goal", description == null || description.isBlank()
                ? "Imported legacy goal" : description, Set.of(), List.of());
    }

    /** An extra subgoal (an augmentation, T2-EI) is optional for its parent's closure; any other is required. */
    public static GoalRelationshipType relationshipType(GoalView entry) {
        return entry.getMetadata() != null && GoalPlannerService.SUBGOAL_ORIGIN_EXTRA.equals(
                entry.getMetadata().get(GoalPlannerService.SUBGOAL_ORIGIN_KEY))
                ? GoalRelationshipType.OPTIONAL_SUBGOAL : GoalRelationshipType.REQUIRED_SUBGOAL;
    }

    /**
     * The planner's status for a committed one. The planner has no status for a goal that is created but not yet
     * active, or suspended; no production transition produces either, so meeting one is an error, not ACTIVE.
     */
    public static GoalStatus plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus status) {
        return switch (status) {
            case ACTIVE -> GoalStatus.ACTIVE;
            case CREATED, SUSPENDED -> throw new IllegalStateException("The planner has no status for a " + status + " goal");
            case FULFILLED -> GoalStatus.COMPLETED;
            case FAILED -> GoalStatus.GIVEN_UP;
            case SUBSUMED, CANCELLED -> GoalStatus.SUBSUMED;
        };
    }

    public static GoalDispositionRecorded.Kind kind(GoalDisposition disposition) {
        return switch (disposition) {
            case DELEGATED -> GoalDispositionRecorded.Kind.DELEGATED;
            case GRADUATED -> GoalDispositionRecorded.Kind.GRADUATED;
            case SUBSUMED -> GoalDispositionRecorded.Kind.SUBSUMED;
            case ABANDONED -> GoalDispositionRecorded.Kind.ABANDONED;
            case REOPENED -> GoalDispositionRecorded.Kind.REOPENED;
            case REGROUNDED -> GoalDispositionRecorded.Kind.REGROUNDED;
        };
    }

    // T4-MJ: the planner's metadata keys that hold a goal's planning (GoalPlanning), each read and written only here.
    private static final String INPUT_ID = "inputId";
    private static final String SOURCE_GOAL_ID = "sourceGoalId";
    private static final String EARNED_BY = "earnedBy";
    private static final String PLAN_RATIONALE = "planRationale";
    private static final String UNDEFINED_SYMBOLS = "undefinedSymbols";
    private static final String CRITERIA_BINDING = "criteriaBinding";
    private static final String ORIGINATING_GATE = com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY;
    private static final String CLAIM = com.walpro.autobuilder.run.build.BlockerTypes.BOOT_CLAIM_KEY;
    private static final String CLAIMED_CRITERIA = com.walpro.autobuilder.run.build.BlockerTypes.BOOT_CLAIM_CRITERIA_KEY;
    private static final String BLOCKER_TYPE = com.walpro.autobuilder.run.build.BlockerTypes.METADATA_KEY;
    private static final String INTENT_CHECK = com.walpro.autobuilder.goal.IntentCheck.WORK_ITEM_KEY;

    /**
     * T4-MJ: every metadata key that is part of a goal's definition -- its criteria, its kind, and its planning. A
     * change to one of these is admitted to the journal when it is made.
     */
    static final List<String> DEFINITION_KEYS = List.of("acceptanceCriteria", GoalPlannerService.SUBGOAL_ORIGIN_KEY,
            INPUT_ID, SOURCE_GOAL_ID, EARNED_BY, PLAN_RATIONALE, UNDEFINED_SYMBOLS, CRITERIA_BINDING, ORIGINATING_GATE,
            CLAIM, CLAIMED_CRITERIA, BLOCKER_TYPE, INTENT_CHECK, SubsumptionReason.METADATA_KEY,
            GoalPlannerService.LET_GO_KEY);

    /** T4-MJ: the planning the planner's goal records, read from its metadata. */
    public static GoalPlanning planning(GoalView goal) {
        Map<String, ?> m = goal.getMetadata() == null ? Map.of() : goal.getMetadata();
        GoalPlanning.WorkItem workItem = null;
        if (text(m, ORIGINATING_GATE) != null || text(m, CLAIM) != null || !texts(m, CLAIMED_CRITERIA).isEmpty()
                || text(m, BLOCKER_TYPE) != null || "true".equals(text(m, INTENT_CHECK))) {
            workItem = new GoalPlanning.WorkItem(text(m, ORIGINATING_GATE), text(m, CLAIM), texts(m, CLAIMED_CRITERIA),
                    text(m, BLOCKER_TYPE), "true".equals(text(m, INTENT_CHECK)));
        }
        String symbols = text(m, UNDEFINED_SYMBOLS);
        var binding = new LinkedHashMap<String, String>();
        if (m.get(CRITERIA_BINDING) instanceof Map<?, ?> stored) {
            stored.forEach((k, v) -> { if (k != null && v != null) binding.put(k.toString(), v.toString()); });
        }
        return new GoalPlanning(text(m, INPUT_ID), text(m, SOURCE_GOAL_ID), text(m, EARNED_BY), text(m, PLAN_RATIONALE),
                symbols == null || symbols.isBlank() ? List.of() : List.of(symbols.split(",")), binding, workItem,
                text(m, SubsumptionReason.METADATA_KEY), Boolean.TRUE.equals(m.get(GoalPlannerService.LET_GO_KEY)));
    }

    /** T4-MJ: writes {@code planning} into the planner's goal metadata; whether anything changed. */
    static boolean applyPlanning(GoalEntity goal, GoalPlanning planning) {
        if (planning(goal).equals(planning)) return false;
        if (goal.getMetadata() == null) goal.setMetadata(new HashMap<>());
        Map<String, Object> m = goal.getMetadata();
        put(m, INPUT_ID, planning.inputId());
        put(m, SOURCE_GOAL_ID, planning.sourceGoalId());
        put(m, EARNED_BY, planning.earnedBy());
        put(m, PLAN_RATIONALE, planning.rationale());
        put(m, UNDEFINED_SYMBOLS, planning.undefinedSymbols().isEmpty() ? null : String.join(",", planning.undefinedSymbols()));
        put(m, CRITERIA_BINDING, planning.criteriaBinding().isEmpty() ? null : new HashMap<>(planning.criteriaBinding()));
        var item = planning.workItem();
        put(m, ORIGINATING_GATE, item == null ? null : item.originatingGate());
        put(m, CLAIM, item == null ? null : item.claim());
        put(m, CLAIMED_CRITERIA, item == null || item.claimedCriteria().isEmpty() ? null : new ArrayList<>(item.claimedCriteria()));
        put(m, BLOCKER_TYPE, item == null ? null : item.blockerType());
        put(m, INTENT_CHECK, item != null && item.intentCheck() ? "true" : null);
        put(m, SubsumptionReason.METADATA_KEY, planning.subsumptionReason());
        put(m, GoalPlannerService.LET_GO_KEY, planning.letGoWithObjectiveMet() ? Boolean.TRUE : null);
        return true;
    }

    private static String text(Map<String, ?> m, String key) {
        Object value = m.get(key);
        return value == null ? null : value.toString();
    }

    private static List<String> texts(Map<String, ?> m, String key) {
        return m.get(key) instanceof java.util.Collection<?> values
                ? values.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList() : List.of();
    }

    private static void put(Map<String, Object> m, String key, Object value) {
        if (value == null) m.remove(key);
        else m.put(key, value);
    }

    /**
     * T4-MJ: puts a committed goal's wording, declared criteria and kind (required or optional) onto the planner's
     * goal, as the journal has them. The journal judges a goal that declares no criteria on its objective, so a
     * criteria list that is only the objective means none were declared.
     *
     * @return whether the planner's goal changed
     */
    public static boolean applyCommittedDefinition(GoalEntity goal, GoalLifecycleCommands.CommittedGoal published) {
        if (goal.getMetadata() == null) goal.setMetadata(new java.util.HashMap<>());
        boolean changed = false;
        if (published.description() != null && !published.description().equals(goal.getDescription())
                && !(goal.getDescription() == null || goal.getDescription().isBlank())) {
            goal.setDescription(published.description());
            changed = true;
        }
        var declared = published.criteria().equals(List.of(published.description())) ? List.<String>of() : published.criteria();
        Object stored = goal.getMetadata().get("acceptanceCriteria");
        var current = stored instanceof java.util.Collection<?> values
                ? values.stream().filter(String.class::isInstance).map(String.class::cast).filter(t -> !t.isBlank()).distinct().toList()
                : List.<String>of();
        if (!declared.equals(current)) {
            if (declared.isEmpty()) goal.getMetadata().remove("acceptanceCriteria");
            else goal.getMetadata().put("acceptanceCriteria", new java.util.ArrayList<>(declared));
            changed = true;
        }
        if (applyPlanning(goal, published.planning())) changed = true;
        if (goal.getParentId() != null) {
            var origin = published.optional() ? GoalPlannerService.SUBGOAL_ORIGIN_EXTRA : GoalPlannerService.SUBGOAL_ORIGIN_REQUIRED;
            if (!origin.equals(goal.getMetadata().get(GoalPlannerService.SUBGOAL_ORIGIN_KEY))) {
                goal.getMetadata().put(GoalPlannerService.SUBGOAL_ORIGIN_KEY, origin);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Puts a committed goal's status, the time it was decided and its rationale onto the planner's goal, as the
     * journal has them. A goal that reopens loses its criteria bank: reopened work earns its closure again.
     *
     * @return whether the planner's goal changed
     */
    public static boolean applyCommittedStatus(GoalEntity goal, GoalLifecycleCommands.CommittedGoal published) {
        var status = published.status();
        if (published.decidedAt() == null && goal.getStatus() == status) return false;
        var terminalAt = published.decidedAt() != null ? published.decidedAt() : java.time.Instant.now();
        var completed = status == GoalStatus.COMPLETED ? terminalAt : null;
        var givenUp = status == GoalStatus.SUBSUMED || status == GoalStatus.GIVEN_UP ? terminalAt : null;
        var rationale = status == GoalStatus.ACTIVE ? null
                : published.decidedAt() != null ? published.rationale() : goal.getResolution();
        if (goal.getStatus() == status && java.util.Objects.equals(goal.getCompleted(), completed)
                && java.util.Objects.equals(goal.getGivenUp(), givenUp) && java.util.Objects.equals(goal.getResolution(), rationale)) return false;
        if (goal.getStatus() != status && status == GoalStatus.ACTIVE && goal.getMetadata() != null) {
            goal.getMetadata().remove("criteriaPassStatus");
        }
        goal.setStatus(status);
        goal.setCompleted(completed);
        goal.setGivenUp(givenUp);
        goal.setResolution(rationale);
        return true;
    }

    /**
     * T4-DQ: puts the status a rewind restored -- the checkpoint's fold, which the journal was restored to first --
     * onto the planner's goal; a timestamp the status no longer has is cleared.
     */
    static void applyRewoundStatus(GoalEntity goal, GoalStatus status) {
        goal.setStatus(status);
        if (status != GoalStatus.COMPLETED) goal.setCompleted(null);
        if (status != GoalStatus.GIVEN_UP) goal.setGivenUp(null);
    }

}
