package com.walpro.autobuilder.kernel.domain.goal;

import java.util.List;

/**
 * Summarizes readiness for fulfillment by listing satisfied criteria, unsatisfied
 * criteria and lifecycle blockers. A fulfillment event would record the final decision.
 */
public record GoalCompletionReport(
        GoalId goalId,
        List<CriterionId> satisfiedCriteria,
        List<CriterionId> unsatisfiedCriteria,
        List<String> blockers
) {

    public GoalCompletionReport {
        satisfiedCriteria =
                List.copyOf(satisfiedCriteria);

        unsatisfiedCriteria =
                List.copyOf(unsatisfiedCriteria);

        blockers = List.copyOf(blockers);
    }

    public boolean canComplete() {
        return unsatisfiedCriteria.isEmpty()
                && blockers.isEmpty();
    }
}