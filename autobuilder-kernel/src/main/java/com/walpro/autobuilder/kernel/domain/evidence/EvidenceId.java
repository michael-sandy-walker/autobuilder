package com.walpro.autobuilder.kernel.domain.evidence;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record EvidenceId(UUID value) implements DomainId<UUID> {

    public EvidenceId {
        Objects.requireNonNull(value);
    }

    public static EvidenceId of(String value) {
        return new EvidenceId(UUID.fromString(value));
    }

    public static EvidenceId random() {
        return new EvidenceId(UUID.randomUUID());
    }
}