package com.walpro.autobuilder.kernel.handler.goal;

import com.walpro.autobuilder.kernel.command.goal.CreateGoalCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;

/**
 * Checks uniqueness and parent existence, then emits a creation event for a goal
 * in the CREATED state. Planning and activation belong to separate operations.
 */
public final class CreateGoalHandler
        implements CommandHandler<CreateGoalCommand> {

    @Override
    public Class<CreateGoalCommand> commandType() {
        return CreateGoalCommand.class;
    }

    @Override
    public KernelDecision handle(
            CreateGoalCommand command,
            KernelSnapshot snapshot,
            DecisionContext context
    ) {

        if (snapshot.containsGoal(command.goalId())) {
            return Rejected.of(
                    RejectionCode.GOAL_ALREADY_EXISTS
            );
        }

        if (command.parentGoalId().isPresent()
                && !snapshot.containsGoal(
                command.parentGoalId().get())) {

            return Rejected.of(
                    RejectionCode.PARENT_GOAL_NOT_FOUND
            );
        }

        Goal goal = new Goal(
                command.goalId(),
                command.parentGoalId(),
                command.specification(),
                command.constraints(),
                command.completionCriteria(),
                GoalStatus.CREATED
        );

        return new Accepted(
                List.of(new GoalCreated(goal))
        );
    }
}