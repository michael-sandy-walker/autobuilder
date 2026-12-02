package com.walpro.autobuilder.kernel.event.capability;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityPromotion;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record CapabilityPromoted(
        CapabilityPromotion promotion
) implements DomainEvent {}