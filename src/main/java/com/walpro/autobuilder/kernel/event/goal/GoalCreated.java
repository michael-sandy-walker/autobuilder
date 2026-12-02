package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record GoalCreated(
        Goal goal
) implements DomainEvent {}