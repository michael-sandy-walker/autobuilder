package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Optional;

public record CapabilityRetired(
        CapabilityReference capability,
        Optional<CapabilityReference> successor,
        String reason
) implements DomainEvent {}