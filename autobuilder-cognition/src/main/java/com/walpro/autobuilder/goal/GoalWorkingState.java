package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;

/**
 * T4-MD step 5: a goal's working state -- what the run counts and notes about a goal while working on it, as opposed to
 * its definition (wording, criteria, origin, planning), which the journal admits. Kept on the goal's metadata map,
 * which refuses a definition key; saved with the goal (goal stack and graph) and checkpointed, never journaled. Every
 * key the run uses is named here, so the whole working state reads in one place. The criteria bank and fail streaks
 * are working state too, with their own owner: {@link CriteriaLedger}.
 */
public final class GoalWorkingState {
    private GoalWorkingState() {}

    /** Merges that landed for the goal (IntegrationCoordinator). */
    public static final String MERGES = "mergeCount";
    /** Cycles in a row that stagnated on the goal; reset when a retry is granted (T2-EI slice 1b). */
    public static final String STAGNATING_CYCLES = "cumulativeStagnatingCycles";
    /** T1-AR, T1-BY: how often the goal's give-up was postponed because its cycle merged -- over the goal's life. */
    public static final String POSTPONED_GIVE_UPS = "postponedGiveUps";
    /** Reopenings of a completed blocker whose banked criteria contradicted it at the closure edge (at most one). */
    public static final String CLOSURE_EDGE_REOPENS = "closureEdgeReopens";
    /** T6-T: reopenings of a given-up blocker because the operator's suite improved since (at most one). */
    public static final String SUITE_MOVED_REOPENS = "suiteMovedReopens";
    /** T6-T: whether the operator's suite compiled when the goal was given up. */
    public static final String SUITE_AT_GIVE_UP_COMPILES = "suiteAtGiveUpCompiles";
    /** T6-T: how many of the operator's tests failed when the goal was given up. */
    public static final String SUITE_AT_GIVE_UP_FAILING = "suiteAtGiveUpFailing";
    /** T1-EI: times the planner proposed the goal again after it was given up. */
    public static final String REPROPOSALS = "reproposals";
    /** T1-EI: the cycle of the last such proposal. */
    public static final String LAST_REPROPOSED_CYCLE = "lastReproposedCycle";
    /** T1-EI: times the goal was reactivated after being given up. */
    public static final String REACTIVATIONS = "reactivations";
    /** The planner has filled this parent once (a parent is planned under once before it may be finished). */
    public static final String PLANNED_ONCE = "plannedOnce";
    /** T1-DG: the planning wave that created the goal (on the root: the highest wave so far). */
    public static final String PLANNING_RUN = "planningRunId";
    /** The subgoals evolution asked for while working on the goal. */
    public static final String SUBGOAL_REQUESTS = "subgoalRequests";
    /** The files merged for the goal. */
    public static final String MERGED_FILES = "mergedFiles";
    /** The project a goal came from when projects were merged. */
    public static final String MERGED_FROM = "mergedFrom";
    /** The input conflict a goal was raised to settle (T4-EC). */
    public static final String CONFLICT_ID = "conflictId";
    /** The kind of build error a build-fix item was raised for. */
    public static final String BUILD_ERROR_KIND = "buildErrorKind";

    /** The counter under {@code key}; 0 when absent (or no goal). */
    public static int count(GoalView goal, String key) {
        return goal != null && goal.getMetadata().get(key) instanceof Number n ? n.intValue() : 0;
    }

    /** Adds one to the counter under {@code key}; the caller saves the goal. */
    public static void increment(GoalEntity goal, String key) {
        goal.getMetadata().put(key, count(goal, key) + 1);
    }

    /** Sets the counter under {@code key} back to 0; the caller saves the goal. */
    public static void reset(GoalEntity goal, String key) {
        goal.getMetadata().put(key, 0);
    }

    /**
     * T4-BZ-3 (I6): the subgoal-scoped open requests stored under {@link #SUBGOAL_REQUESTS} (see
     * {@link GoalCommands#saveSubgoalRequests}); empty if none. An entry that does not read is left out.
     */
    public static java.util.List<com.walpro.autobuilder.run.ChannelRequest> subgoalRequests(GoalView goal) {
        if (goal == null || goal.getMetadata() == null) return java.util.List.of();
        Object raw = goal.getMetadata().get(SUBGOAL_REQUESTS);
        if (!(raw instanceof java.util.Map<?, ?> rawMap)) return java.util.List.of();
        java.util.List<com.walpro.autobuilder.run.ChannelRequest> result = new java.util.ArrayList<>();
        for (java.util.Map.Entry<?, ?> entry : rawMap.entrySet()) {
            try {
                String typeName = String.valueOf(entry.getKey());
                if (!(entry.getValue() instanceof java.util.Map<?, ?> m)) continue;
                double urgency = ((Number) m.get("urgency")).doubleValue();
                int age = ((Number) m.get("age")).intValue();
                Object rawSource = m.get("source");
                String source = rawSource != null ? String.valueOf(rawSource) : "restored";
                Integer validity = m.get("validForCycles") instanceof Number n ? n.intValue() : null;
                result.add(new com.walpro.autobuilder.run.ChannelRequest(
                        com.walpro.autobuilder.run.SignalType.of(typeName), urgency, source, goal.getId(), age, validity,
                        java.util.Map.of()));
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger(GoalWorkingState.class)
                        .warn("Failed to deserialize subgoal request entry '{}': {}", entry.getKey(), e.getMessage());
            }
        }
        return result;
    }
}
