package com.walpro.autobuilder.kernel.event.policy;

import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record PolicyDeactivated(
        PolicyReference policy,
        String reason
) implements DomainEvent {}