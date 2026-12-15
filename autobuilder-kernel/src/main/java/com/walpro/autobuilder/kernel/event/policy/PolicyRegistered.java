package com.walpro.autobuilder.kernel.event.policy;

import com.walpro.autobuilder.kernel.domain.policy.PolicyDescriptor;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record PolicyRegistered(
        PolicyDescriptor descriptor
) implements DomainEvent {}