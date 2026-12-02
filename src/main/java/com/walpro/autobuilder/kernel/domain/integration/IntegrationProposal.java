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
        Set<EvidenceId> supportingEvidence
) {
    public IntegrationProposal {
        Objects.requireNonNull(id);
        Objects.requireNonNull(changes);
        contributors = Set.copyOf(contributors);
        supportingEvidence = Set.copyOf(supportingEvidence);
        if (contributors.isEmpty() || supportingEvidence.isEmpty()) {
            throw new IllegalArgumentException("An integration requires contributors and synthesis evidence");
        }
    }
}
