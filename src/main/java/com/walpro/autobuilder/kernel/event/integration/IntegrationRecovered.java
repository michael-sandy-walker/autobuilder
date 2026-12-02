package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;
import java.util.UUID;

public record IntegrationRecovered(
        IntegrationId integrationId,
        UUID verifiedRecoveryReceiptId,
        Set<EvidenceId> recoveryEvidence,
        IntegrationStatus resultingStatus,
        String explanation
) implements DomainEvent {

    public IntegrationRecovered {
        recoveryEvidence =
                Set.copyOf(recoveryEvidence);
    }
}