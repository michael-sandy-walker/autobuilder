package com.walpro.autobuilder.kernel.domain.goal;

import java.util.List;
import java.util.Optional;

public record Goal(
        GoalId id,
        Optional<GoalId> parentGoalId,
        GoalSpecification specification,
        List<GoalConstraint> constraints,
        List<CompletionCriterion> completionCriteria,
        GoalStatus status
) {

    public Goal {
        constraints = List.copyOf(constraints);
        completionCriteria =
                List.copyOf(completionCriteria);
    }

    public Goal withStatus(GoalStatus newStatus) {
        return new Goal(
                id,
                parentGoalId,
                specification,
                constraints,
                completionCriteria,
                newStatus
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
