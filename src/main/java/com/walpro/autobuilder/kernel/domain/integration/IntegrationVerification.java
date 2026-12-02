package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;

import java.time.Instant;
import java.util.Set;

public record IntegrationVerification(
        IntegrationId integrationId,
        ActorId verifiedBy,
        CapabilityReference verifier,
        Set<ArtifactReference> verifiedArtifacts,
        Set<EvidenceId> supportingEvidence,
        Instant verifiedAt
) {

    public IntegrationVerification {
        verifiedArtifacts =
                Set.copyOf(verifiedArtifacts);

        supportingEvidence =
                Set.copyOf(supportingEvidence);
    }
}