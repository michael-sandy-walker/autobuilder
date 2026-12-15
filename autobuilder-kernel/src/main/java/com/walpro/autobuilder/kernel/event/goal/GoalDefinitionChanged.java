package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

/** Versioned definition and incoming relations for a goal. The source reference is a projection key. */
public record GoalDefinitionChanged(Goal goal, Set<GoalRelationship> relationships, String sourceReference)
        implements DomainEvent {
    public GoalDefinitionChanged {
        relationships = Set.copyOf(relationships);
    }
}
