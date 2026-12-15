package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;

import java.util.Objects;
import java.util.Set;

/** Exact synthesized output proposed for publication, with its contributors and evidence. */
public record IntegrationProposal(
        IntegrationId id,
        Set<MutationId> contributors,
        ArtifactChangeSet changes,
        Set<EvidenceId> supportingEvidence,
        boolean standaloneRepair
) {
    public IntegrationProposal(IntegrationId id, Set<MutationId> contributors, ArtifactChangeSet changes,
                               Set<EvidenceId> supportingEvidence) {
        this(id, contributors, changes, supportingEvidence, false);
    }

    public IntegrationProposal {
        Objects.requireNonNull(id);
        Objects.requireNonNull(changes);
        contributors = Set.copyOf(contributors);
        supportingEvidence = Set.copyOf(supportingEvidence);
        if (supportingEvidence.isEmpty() || contributors.isEmpty() != standaloneRepair) {
            throw new IllegalArgumentException("An integration requires synthesis evidence and either contributors or a standalone repair");
        }
    }
}
