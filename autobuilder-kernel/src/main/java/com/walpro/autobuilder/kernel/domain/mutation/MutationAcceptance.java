package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;

/**
 * Records the authority, evidence, policy versions and rationale behind accepting
 * a proposal. The actual artifact changes belong to the integration lifecycle.
 */
public record MutationAcceptance(
        ActorId acceptedBy,
        Set<EvidenceId> supportingEvidence,
        Set<PolicyReference> evaluatedPolicies,
        String justification,
        Instant acceptedAt
) {

    public MutationAcceptance {
        supportingEvidence =
                Set.copyOf(supportingEvidence);

        evaluatedPolicies =
                Set.copyOf(evaluatedPolicies);
    }
}