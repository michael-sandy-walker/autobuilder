package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record CriterionId(UUID value) implements DomainId<UUID> {

    public CriterionId {
        Objects.requireNonNull(value);
    }

    public static CriterionId of(String value) {
        return new CriterionId(UUID.fromString(value));
    }

    public static CriterionId random() {
        return new CriterionId(UUID.randomUUID());
    }
}