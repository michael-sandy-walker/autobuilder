package com.walpro.autobuilder.kernel.command.capability;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;

import java.time.Instant;
import java.util.Set;

public final class CapabilityExecutionCommands {
    private CapabilityExecutionCommands() {}

    public record Start(CommandMetadata metadata, ExecutionAttemptId attemptId, GoalId goalId,
                        CapabilityReference capability, Set<ArtifactId> writableArtifacts,
                        Instant deadline) implements KernelCommand {
        public Start {
            writableArtifacts = Set.copyOf(writableArtifacts);
        }
    }

    public record Finish(CommandMetadata metadata, ExecutionAttemptId attemptId, ExecutionStatus status,
                         String rationale) implements KernelCommand {}
}
