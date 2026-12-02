package com.walpro.autobuilder.kernel.domain.execution;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record ExecutionAttemptId(UUID value) implements DomainId<UUID> {

    public ExecutionAttemptId {
        Objects.requireNonNull(value);
    }

    public static ExecutionAttemptId of(String value) {
        return new ExecutionAttemptId(UUID.fromString(value));
    }

    public static ExecutionAttemptId random() {
        return new ExecutionAttemptId(UUID.randomUUID());
    }
}