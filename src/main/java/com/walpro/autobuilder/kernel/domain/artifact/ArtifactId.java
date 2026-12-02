package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record ArtifactId(UUID value) implements DomainId<UUID> {

    public ArtifactId {
        Objects.requireNonNull(value);
    }

    public static ArtifactId of(String value) {
        return new ArtifactId(UUID.fromString(value));
    }

    public static ArtifactId random() {
        return new ArtifactId(UUID.randomUUID());
    }
}