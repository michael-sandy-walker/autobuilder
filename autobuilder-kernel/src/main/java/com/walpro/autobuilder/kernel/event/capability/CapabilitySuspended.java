package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record CapabilitySuspended(
        CapabilityReference capability,
        String reason
) implements DomainEvent {}