package com.walpro.autobuilder.kernel.domain.authority;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record ActorId(UUID value) implements DomainId<UUID> {

    public ActorId {
        Objects.requireNonNull(value);
    }

    public static ActorId of(String value) {
        return new ActorId(UUID.fromString(value));
    }

    public static ActorId random() {
        return new ActorId(UUID.randomUUID());
    }
}