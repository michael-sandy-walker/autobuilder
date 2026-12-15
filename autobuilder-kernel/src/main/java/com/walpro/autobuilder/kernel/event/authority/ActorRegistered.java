package com.walpro.autobuilder.kernel.event.authority;

import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ActorRegistered(
        Actor actor
) implements DomainEvent {}