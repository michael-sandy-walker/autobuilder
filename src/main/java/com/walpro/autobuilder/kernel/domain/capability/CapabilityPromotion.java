package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record CapabilityPromotion(
        CapabilityReference capability,
        UUID certificationId,
        ActorId promotedBy,
        Set<PolicyReference> evaluatedPolicies,
        String justification,
        Instant promotedAt
) {

    public CapabilityPromotion {
        evaluatedPolicies =
                Set.copyOf(evaluatedPolicies);
    }
}