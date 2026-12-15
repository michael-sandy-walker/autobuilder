package com.walpro.autobuilder.kernel.event;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record EventId(UUID value) implements DomainId<UUID> {

    public EventId {
        Objects.requireNonNull(value);
    }

    public static EventId of(String value) {
        return new EventId(UUID.fromString(value));
    }

    public static EventId random() {
        return new EventId(UUID.randomUUID());
    }
}