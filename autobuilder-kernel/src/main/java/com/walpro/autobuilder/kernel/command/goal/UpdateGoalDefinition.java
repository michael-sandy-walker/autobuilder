package com.walpro.autobuilder.kernel.command.goal;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;

import java.util.Set;

public record UpdateGoalDefinition(CommandMetadata metadata, Goal definition, Set<GoalRelationship> relationships,
                                   String sourceReference) implements KernelCommand {
    public UpdateGoalDefinition {
        relationships = Set.copyOf(relationships);
    }
}
