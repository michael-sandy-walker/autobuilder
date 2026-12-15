package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;

import java.time.Instant;

/**
 * Binds a candidate change set to the goal, execution attempt and actor that
 * produced it. The proposal is retained as its lifecycle advances.
 */
public record MutationProposal(
        MutationId id,
        GoalId goalId,
        ExecutionAttemptId attemptId,
        ActorId proposer,
        ArtifactChangeSet changeSet,
        String rationale,
        Instant proposedAt
) {}