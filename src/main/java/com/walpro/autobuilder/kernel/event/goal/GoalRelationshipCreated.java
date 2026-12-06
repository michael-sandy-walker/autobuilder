package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record GoalRelationshipCreated(
        GoalRelationship relationship
) implements DomainEvent {}