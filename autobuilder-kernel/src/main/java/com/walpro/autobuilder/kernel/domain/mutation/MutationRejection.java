package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;

public record MutationRejection(
        ActorId rejectedBy,
        Set<EvidenceId> supportingEvidence,
        Set<PolicyReference> evaluatedPolicies,
        String reason,
        Instant rejectedAt
) {

    public MutationRejection {
        supportingEvidence =
                Set.copyOf(supportingEvidence);

        evaluatedPolicies =
                Set.copyOf(evaluatedPolicies);
    }
}