package com.walpro.autobuilder.kernel.domain.execution;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record InvocationId(UUID value) implements DomainId<UUID> {

    public InvocationId {
        Objects.requireNonNull(value);
    }

    public static InvocationId of(String value) {
        return new InvocationId(UUID.fromString(value));
    }

    public static InvocationId random() {
        return new InvocationId(UUID.randomUUID());
    }
}