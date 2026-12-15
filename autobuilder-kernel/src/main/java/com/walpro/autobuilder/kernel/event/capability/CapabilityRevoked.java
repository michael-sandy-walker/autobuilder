package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

public record CapabilityRevoked(
        CapabilityReference capability,
        Set<EvidenceId> supportingEvidence,
        String reason
) implements DomainEvent {

    public CapabilityRevoked {
        supportingEvidence =
                Set.copyOf(supportingEvidence);
    }
}