package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record GoalActivated(
        GoalId goalId,
        String reason
) implements DomainEvent {}