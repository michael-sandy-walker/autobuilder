package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.RegisteredCapability;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record CapabilityRegistered(
        RegisteredCapability capability
) implements DomainEvent {}