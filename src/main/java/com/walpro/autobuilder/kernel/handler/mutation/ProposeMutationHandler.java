package com.walpro.autobuilder.kernel.handler.mutation;

import com.walpro.autobuilder.kernel.domain.capability.CandidateWrite;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityExecutionHandlers;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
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
        var registered = snapshot.capabilities().get(attempt.capability());
        if (registered != null) {
            if (!registered.eligibleAt(context.decisionTime())) {
                return Rejected.of(RejectionCode.CAPABILITY_NOT_CERTIFIED);
            }
            var grant = snapshot.authorityGrants().get(new GrantId(attempt.id().value()));
            if (attempt.status() != ExecutionStatus.RUNNING || grant == null || !grant.actor().equals(context.actor())
                    || !grant.permission().equals(CandidateWrite.PROPOSE) || !grant.isValidAt(context.decisionTime())
                    || !registered.executor().equals(context.actor())
                    || snapshot.mutations().values().stream().anyMatch(existing ->
                    existing.proposal().attemptId().equals(attempt.id()))) {
                return Rejected.of(RejectionCode.ATTEMPT_SCOPE_MISMATCH);
            }
            var changes = command.changeSet().changes();
            if (changes.stream().anyMatch(change -> !grant.scope().contains(
                    CapabilityExecutionHandlers.artifactResource(change.artifactId())) || switch (change) {
                case ArtifactCreation creation -> !creation.candidate().createdBy().equals(context.actor());
                case ArtifactModification modification -> !modification.candidate().createdBy().equals(context.actor());
                default -> false;
            })) {
                return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY, "Candidate exceeds its execution grant");
            }
            var violations = ArtifactBaseVersions.validate(changes, snapshot);
            if (!violations.isEmpty()) return new Rejected(violations);
        }
        return Accepted.of(new MutationProposed(new MutationProposal(
                command.mutationId(), command.goalId(), command.attemptId(), context.actor(),
                command.changeSet(), command.rationale(), context.decisionTime()
        )));
    }
}
