package com.walpro.autobuilder.kernel.domain.authority;

import java.util.Set;

public record Actor(
        ActorId id,
        String displayName,
        ActorType type,
        Set<String> trustDomains,
        boolean active
) {

    public Actor {
        trustDomains = Set.copyOf(trustDomains);
    }
}