package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.execution.*;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;

public record ExecutionContext(
        InvocationId invocationId,
        ExecutionAttemptId attemptId,
        GoalId goalId,
        ActorId executor,
        Instant deadline,
        ResourceBudget budget
) {}