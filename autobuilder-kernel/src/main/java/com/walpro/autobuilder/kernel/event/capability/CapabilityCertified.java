package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityCertification;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record CapabilityCertified(
        CapabilityCertification certification
) implements DomainEvent {}