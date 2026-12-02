package com.walpro.autobuilder.kernel.handler.mutation;

import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.lifecycle.MutationAcceptanceEvaluator;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

/**
 * Checks that the stored proposal is awaiting a decision and its goal is active.
 * The acceptance evaluator judges the cited evidence. The resulting event records
 * who accepted the proposal, why, and which policies informed the decision.
 */
public final class AcceptMutationHandler
        implements CommandHandler<AcceptMutationCommand> {

    private final MutationAcceptanceEvaluator evaluator;

    public AcceptMutationHandler(
            MutationAcceptanceEvaluator evaluator
    ) {
        this.evaluator = evaluator;
    }

    @Override
    public Class<AcceptMutationCommand> commandType() {
        return AcceptMutationCommand.class;
    }

    @Override
    public KernelDecision handle(
            AcceptMutationCommand command,
            KernelSnapshot snapshot,
            DecisionContext context
    ) {

        var candidate = snapshot.findMutation(
                command.mutationId()
        );

        if (candidate.isEmpty()) {
            return Rejected.of(
                    RejectionCode.MUTATION_NOT_FOUND
            );
        }

        Mutation mutation = candidate.get();

        if (mutation.status() != MutationStatus.PROPOSED) {
            return Rejected.of(
                    RejectionCode.INVALID_STATE_TRANSITION
            );
        }

        if (!snapshot.isGoalActive(mutation.goalId())) {
            return Rejected.of(
                    RejectionCode.GOAL_NOT_ACTIVE
            );
        }

        var violations = evaluator.evaluate(
                mutation,
                command.supportingEvidence(),
                snapshot,
                context
        );

        if (!violations.isEmpty()) {
            return new Rejected(violations);
        }

        var acceptance = new MutationAcceptance(
                context.actor(),
                command.supportingEvidence(),
                context.evaluatedPolicies(),
                command.justification(),
                context.decisionTime()
        );

        return Accepted.of(
                new MutationAccepted(
                        mutation.id(),
                        acceptance
                )
        );
    }
}