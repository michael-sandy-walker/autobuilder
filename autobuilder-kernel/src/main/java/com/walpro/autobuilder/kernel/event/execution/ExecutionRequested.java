package com.walpro.autobuilder.kernel.event.execution;

import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ExecutionRequested(
        ExecutionAttempt attempt
) implements DomainEvent {}