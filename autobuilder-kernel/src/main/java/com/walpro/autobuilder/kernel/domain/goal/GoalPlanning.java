package com.walpro.autobuilder.kernel.domain.goal;

import java.util.List;
import java.util.Map;

/**
 * T4-MJ: what the planner records about a goal beyond its specification -- where it came from, how it was planned,
 * and how its planning ended. Part of the goal's definition, so the journal is its source; none of it changes what
 * the goal asks for, so a change never reopens a fulfilled goal. A {@code null} field was not recorded.
 *
 * @param inputId               the project input the goal was made from
 * @param sourceGoalId          the goal it was copied from when projects were brought together
 * @param earnedBy              how a goal an imported project had already reached earned its criteria
 * @param rationale             the planner's stated reason for the plan this goal is part of
 * @param undefinedSymbols      names the goal refers to that the project does not define yet
 * @param criteriaBinding       per 1-based criterion: {@code SPEC} (stated by the specification) or {@code AUTHORED}
 * @param workItem              set when a check raised the goal as work
 * @param subsumptionReason     why the goal was retired as covered by other work
 * @param letGoWithObjectiveMet the goal was let go: its objective met, its own criteria refused again and again
 */
public record GoalPlanning(
        String inputId,
        String sourceGoalId,
        String earnedBy,
        String rationale,
        List<String> undefinedSymbols,
        Map<String, String> criteriaBinding,
        WorkItem workItem,
        String subsumptionReason,
        boolean letGoWithObjectiveMet
) {
    public static final GoalPlanning NONE = new GoalPlanning(null, null, null, null, List.of(), Map.of(), null, null, false);

    public GoalPlanning {
        undefinedSymbols = undefinedSymbols == null ? List.of() : List.copyOf(undefinedSymbols);
        criteriaBinding = criteriaBinding == null ? Map.of() : Map.copyOf(criteriaBinding);
    }

    /**
     * What a check that raised the goal recorded about it. A {@code null} field was not recorded.
     *
     * @param originatingGate the check that raised it
     * @param claim           what the item claims of the artifact (that it serves, or named criteria)
     * @param claimedCriteria the criteria the item was raised from
     * @param blockerType     the kind of blocker it addresses
     * @param intentCheck     raised by the intent check
     */
    public record WorkItem(String originatingGate, String claim, List<String> claimedCriteria, String blockerType,
                           boolean intentCheck) {
        public WorkItem {
            claimedCriteria = claimedCriteria == null ? List.of() : List.copyOf(claimedCriteria);
        }
    }
}
