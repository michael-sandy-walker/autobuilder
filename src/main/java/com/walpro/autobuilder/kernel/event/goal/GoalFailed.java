package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

public record GoalFailed(
        GoalId goalId,
        Set<EvidenceId> evidence,
        String reason
) implements DomainEvent {

    public GoalFailed {
        evidence = Set.copyOf(evidence);
    }
}