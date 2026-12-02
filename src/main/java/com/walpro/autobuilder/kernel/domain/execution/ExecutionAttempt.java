package com.walpro.autobuilder.kernel.domain.execution;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;
import java.util.Optional;

public record ExecutionAttempt(
        ExecutionAttemptId id,
        Optional<ExecutionAttemptId> parentAttemptId,
        GoalId goalId,
        CapabilityReference capability,
        ActorId executor,
        ExecutionStatus status,
        Instant requestedAt,
        Optional<Instant> startedAt,
        Optional<Instant> completedAt
) {}