package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

public record IntegrationFailure(
        IntegrationId integrationId,
        String errorCode,
        String explanation,
        Set<ArtifactId> potentiallyAffectedArtifacts,
        Optional<ContentReference> diagnostics,
        boolean recoveryRequired,
        Instant failedAt
) {

    public IntegrationFailure {
        potentiallyAffectedArtifacts =
                Set.copyOf(potentiallyAffectedArtifacts);
    }
}