package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record MutationId(UUID value) implements DomainId<UUID> {

    public MutationId {
        Objects.requireNonNull(value);
    }

    public static MutationId of(String value) {
        return new MutationId(UUID.fromString(value));
    }

    public static MutationId random() {
        return new MutationId(UUID.randomUUID());
    }
}