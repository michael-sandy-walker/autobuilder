package com.walpro.autobuilder.kernel.event.evidence;

import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.UUID;

public record EvidenceVerificationRevoked(
        EvidenceId evidenceId,
        UUID verificationId,
        String reason
) implements DomainEvent {}