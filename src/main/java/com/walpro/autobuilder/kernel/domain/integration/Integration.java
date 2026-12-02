package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.domain.artifact.*;

import java.util.List;
import java.util.Map;

/**
 * Tracks application of an accepted mutation through reservation, execution and
 * verification, including states that require recovery.
 */
public record Integration(
        IntegrationId id,
        MutationId mutationId,
        IntegrationStatus status,
        List<ArtifactReservation> reservations,
        Map<ArtifactId, ArtifactReference> resultingArtifacts
) {

    public Integration {
        reservations = List.copyOf(reservations);

        resultingArtifacts =
                Map.copyOf(resultingArtifacts);
    }
}