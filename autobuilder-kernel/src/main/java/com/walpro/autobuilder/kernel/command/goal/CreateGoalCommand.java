package com.walpro.autobuilder.kernel.command.goal;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.goal.*;

import java.util.List;
import java.util.Optional;

/**
 * Submits a goal specification, constraints and completion criteria chosen by a
 * planner or operator. Activation is a separate lifecycle transition.
 */
public record CreateGoalCommand(
        CommandMetadata metadata,
        GoalId goalId,
        Optional<GoalId> parentGoalId,
        GoalSpecification specification,
        List<GoalConstraint> constraints,
        List<CompletionCriterion> completionCriteria
) implements KernelCommand {

    public CreateGoalCommand {
        constraints = List.copyOf(constraints);
        completionCriteria = List.copyOf(completionCriteria);
    }
}