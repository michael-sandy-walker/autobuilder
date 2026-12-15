package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record GoalFulfillment(
        GoalId goalId,
        ActorId fulfilledBy,
        Set<CriterionId> satisfiedCriteria,
        Set<UUID> assessmentIds,
        Set<EvidenceId> completionEvidence,
        Set<PolicyReference> evaluatedPolicies,
        String summary,
        Instant fulfilledAt
) {

    public GoalFulfillment {
        satisfiedCriteria =
                Set.copyOf(satisfiedCriteria);

        assessmentIds =
                Set.copyOf(assessmentIds);

        completionEvidence =
                Set.copyOf(completionEvidence);

        evaluatedPolicies =
                Set.copyOf(evaluatedPolicies);
    }
}