package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.util.UUID;

public record GoalConstraint(
        UUID constraintId,
        ConstraintType type,
        String description,
        ContentReference specification,
        ConstraintSeverity severity
) {}