package com.walpro.autobuilder.kernel.event.execution;

import com.walpro.autobuilder.kernel.domain.execution.*;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Optional;

public record ExecutionCompleted(
        ExecutionAttemptId attemptId,
        ExecutionStatus resultingStatus,
        Optional<ContentReference> executionReport,
        String explanation
) implements DomainEvent {

    public ExecutionCompleted {
        switch (resultingStatus) {
            case SUCCEEDED, FAILED,
                 CANCELLED, TIMED_OUT -> {}

            default -> throw new IllegalArgumentException(
                    "Execution status must be terminal"
            );
        }
    }
}