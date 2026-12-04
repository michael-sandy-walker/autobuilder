package com.walpro.autobuilder.kernel.command.goal;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;

import java.util.Set;

public record FulfillGoal(CommandMetadata metadata, GoalId goalId, Set<EvidenceId> evidence,
                          String rationale) implements KernelCommand {
    public FulfillGoal {
        evidence = Set.copyOf(evidence);
    }
}
