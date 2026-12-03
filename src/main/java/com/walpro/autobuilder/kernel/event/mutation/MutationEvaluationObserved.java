package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Map;

/** Preserves the exact observed proposal and evaluation before an acceptance command is submitted. */
public record MutationEvaluationObserved(MutationProposal proposal, ExecutionAttempt attempt, Evidence evidence,
                                         String legacyCycle, Map<String, ArtifactRevision> baseline)
        implements DomainEvent {
    public MutationEvaluationObserved {
        baseline = Map.copyOf(baseline);
    }
}
