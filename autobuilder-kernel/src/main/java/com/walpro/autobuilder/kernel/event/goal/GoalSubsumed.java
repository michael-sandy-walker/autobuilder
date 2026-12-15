package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

/** Other work covers the goal, so it is retired without its criteria being claimed met. */
public record GoalSubsumed(
        GoalId goalId,
        String reason
) implements DomainEvent {}
