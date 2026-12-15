package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record GoalId(UUID value) implements DomainId<UUID> {

    public GoalId {
        Objects.requireNonNull(value);
    }

    public static GoalId of(String value) {
        return new GoalId(UUID.fromString(value));
    }

    public static GoalId random() {
        return new GoalId(UUID.randomUUID());
    }
}