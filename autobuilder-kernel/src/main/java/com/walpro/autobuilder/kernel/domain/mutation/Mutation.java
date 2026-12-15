package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;

import java.util.List;
import java.util.Optional;

/**
 * Tracks the lifecycle of a proposal and its acceptance record. Integration
 * records separately track execution against the affected artifacts.
 */
public record Mutation(
        MutationProposal proposal,
        MutationStatus status,
        Optional<MutationAcceptance> acceptance
) {

    public MutationId id() {
        return proposal.id();
    }

    public GoalId goalId() {
        return proposal.goalId();
    }

    public List<ArtifactChange> changes() {
        return proposal.changeSet().changes();
    }

    public Mutation withStatus(MutationStatus newStatus) {
        return new Mutation(
                proposal,
                newStatus,
                acceptance
        );
    }

    public Mutation accepted(
            MutationAcceptance decision
    ) {
        return new Mutation(
                proposal,
                MutationStatus.ACCEPTED,
                Optional.of(decision)
        );
    }
}