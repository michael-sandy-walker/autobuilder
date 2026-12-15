package com.walpro.autobuilder.kernel.event.evidence;

import com.walpro.autobuilder.kernel.domain.evidence.EvidenceVerification;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record EvidenceVerified(
        EvidenceVerification verification
) implements DomainEvent {}