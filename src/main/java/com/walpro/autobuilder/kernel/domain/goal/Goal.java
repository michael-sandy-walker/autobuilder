package com.walpro.autobuilder.kernel.domain.goal;

import java.util.List;
import java.util.Optional;

public record Goal(
        GoalId id,
        Optional<GoalId> parentGoalId,
        GoalSpecification specification,
        List<GoalConstraint> constraints,
        List<CompletionCriterion> completionCriteria,
        GoalStatus status,
        GoalPlanning planning
) {

    public Goal {
        constraints = List.copyOf(constraints);
        completionCriteria =
                List.copyOf(completionCriteria);
        // T4-MJ: an event written before the field existed (envelope schema 1) records no planning.
        if (planning == null) planning = GoalPlanning.NONE;
    }

    /** A goal with no planning recorded. */
    public Goal(GoalId id, Optional<GoalId> parentGoalId, GoalSpecification specification,
                List<GoalConstraint> constraints, List<CompletionCriterion> completionCriteria, GoalStatus status) {
        this(id, parentGoalId, specification, constraints, completionCriteria, status, GoalPlanning.NONE);
    }

    public Goal withStatus(GoalStatus newStatus) {
        return new Goal(
                id,
                parentGoalId,
                specification,
                constraints,
                completionCriteria,
                newStatus,
                planning
        );
    }

    public List<CompletionCriterion> requiredCriteria() {
        return completionCriteria.stream()
                .filter(criterion ->
                        criterion.importance()
                                == CriterionImportance.REQUIRED
                )
                .toList();
    }

    public boolean isTerminal() {
        return switch (status) {
            case FULFILLED, FAILED, CANCELLED, SUBSUMED -> true;
            default -> false;
        };
    }
}
