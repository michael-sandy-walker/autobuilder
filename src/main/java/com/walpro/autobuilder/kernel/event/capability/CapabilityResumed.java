package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.UUID;

public record CapabilityResumed(
        CapabilityReference capability,
        UUID validCertificationId,
        String reason
) implements DomainEvent {}