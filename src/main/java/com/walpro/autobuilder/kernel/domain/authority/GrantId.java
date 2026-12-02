package com.walpro.autobuilder.kernel.domain.authority;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record GrantId(UUID value) implements DomainId<UUID> {

    public GrantId {
        Objects.requireNonNull(value);
    }

    public static GrantId of(String value) {
        return new GrantId(UUID.fromString(value));
    }

    public static GrantId random() {
        return new GrantId(UUID.randomUUID());
    }
}