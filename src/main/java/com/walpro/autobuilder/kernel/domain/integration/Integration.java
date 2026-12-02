package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.*;

import java.util.List;
import java.util.Map;

/**
 * Tracks application of a synthesized proposal through reservation, execution and
 * verification, including states that require recovery.
 */
public record Integration(
        IntegrationProposal proposal,
        IntegrationStatus status,
        List<ArtifactReservation> reservations,
        Map<ArtifactId, ArtifactReference> resultingArtifacts
) {

    public Integration {
        reservations = List.copyOf(reservations);

        resultingArtifacts =
                Map.copyOf(resultingArtifacts);
    }
    public IntegrationId id() {
        return proposal.id();
    }
}
