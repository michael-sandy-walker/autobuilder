package com.walpro.autobuilder.kernel.event.policy;

import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Optional;

public record PolicyActivated(
        PolicyReference policy,
        Optional<PolicyReference> supersededPolicy,
        String justification
) implements DomainEvent {}