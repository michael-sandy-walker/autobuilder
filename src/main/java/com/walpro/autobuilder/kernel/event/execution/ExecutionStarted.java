package com.walpro.autobuilder.kernel.event.execution;

import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ExecutionStarted(
        ExecutionAttemptId attemptId
) implements DomainEvent {}