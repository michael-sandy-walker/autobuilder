package com.walpro.autobuilder.kernel.command.mutation;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;

import java.util.Objects;

/** Registers an immutable candidate manifest for an execution attempt. */
public record ProposeMutationCommand(
        CommandMetadata metadata,
        MutationId mutationId,
        GoalId goalId,
        ExecutionAttemptId attemptId,
        ArtifactChangeSet changeSet,
        String rationale
) implements KernelCommand {
    public ProposeMutationCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(mutationId);
        Objects.requireNonNull(goalId);
        Objects.requireNonNull(attemptId);
        Objects.requireNonNull(changeSet);
        Objects.requireNonNull(rationale);
    }
}
