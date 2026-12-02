package com.walpro.autobuilder.kernel.handler.mutation;

import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

/** Attributes the candidate to its registered executor and active goal. */
public final class ProposeMutationHandler implements CommandHandler<ProposeMutationCommand> {
    @Override
    public Class<ProposeMutationCommand> commandType() {
        return ProposeMutationCommand.class;
    }

    @Override
    public KernelDecision handle(
            ProposeMutationCommand command, KernelSnapshot snapshot, DecisionContext context
    ) {
        if (snapshot.containsMutation(command.mutationId())) {
            return Rejected.of(RejectionCode.MUTATION_ALREADY_EXISTS);
        }
        if (!snapshot.isGoalActive(command.goalId())) {
            return Rejected.of(RejectionCode.GOAL_NOT_ACTIVE);
        }
        var attempt = snapshot.attempts().get(command.attemptId());
        if (attempt == null || !attempt.goalId().equals(command.goalId())
                || !attempt.executor().equals(context.actor())) {
            return Rejected.of(RejectionCode.ATTEMPT_SCOPE_MISMATCH);
        }
        return Accepted.of(new MutationProposed(new MutationProposal(
                command.mutationId(), command.goalId(), command.attemptId(), context.actor(),
                command.changeSet(), command.rationale(), context.decisionTime()
        )));
    }
}
