package com.walpro.autobuilder.kernel.domain.goal;

public record GoalRelationship(
        GoalId source,
        GoalId target,
        GoalRelationshipType type
) {}