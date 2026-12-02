package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalFulfillment;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record GoalFulfilled(
        GoalFulfillment fulfillment
) implements DomainEvent {}