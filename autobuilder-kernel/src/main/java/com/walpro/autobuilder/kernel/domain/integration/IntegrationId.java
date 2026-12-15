package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record IntegrationId(UUID value) implements DomainId<UUID> {

    public IntegrationId {
        Objects.requireNonNull(value);
    }

    public static IntegrationId of(String value) {
        return new IntegrationId(UUID.fromString(value));
    }

    public static IntegrationId random() {
        return new IntegrationId(UUID.randomUUID());
    }
}