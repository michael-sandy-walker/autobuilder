package com.walpro.autobuilder.kernel.event.policy;

import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

public record PolicyRevoked(
        PolicyReference policy,
        Set<EvidenceId> supportingEvidence,
        String reason
) implements DomainEvent {

    public PolicyRevoked {
        supportingEvidence =
                Set.copyOf(supportingEvidence);
    }
}