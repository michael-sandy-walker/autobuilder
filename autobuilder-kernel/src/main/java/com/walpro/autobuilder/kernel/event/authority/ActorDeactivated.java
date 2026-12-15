package com.walpro.autobuilder.kernel.event.authority;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ActorDeactivated(
        ActorId actorId,
        String reason
) implements DomainEvent {}