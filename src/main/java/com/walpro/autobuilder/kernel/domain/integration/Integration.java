package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Tracks application of a synthesized proposal through reservation, execution and
 * verification, including states that require recovery.
 */
public record Integration(
        IntegrationProposal proposal,
        IntegrationStatus status,
        List<ArtifactReservation> reservations,
        Map<ArtifactId, ArtifactReference> resultingArtifacts,
        Optional<VerifiedExecutionReceipt> receipt,
        Optional<IntegrationVerification> verification
) {

    public Integration {
        reservations = List.copyOf(reservations);

        resultingArtifacts =
                Map.copyOf(resultingArtifacts);
    }
    public Integration requiringRecovery() {
        return new Integration(proposal, IntegrationStatus.RECOVERY_REQUIRED, reservations, resultingArtifacts, receipt, verification);
    }

    public Integration resolved(IntegrationStatus status, VerifiedExecutionReceipt proof) {
        return new Integration(proposal, status, List.of(), proof.receipt().actualResults(), Optional.of(proof), Optional.empty());
    }

    public Integration verified(IntegrationVerification proof) {
        return new Integration(proposal, IntegrationStatus.VERIFIED, reservations, resultingArtifacts,
                receipt, Optional.of(proof));
    }

    public IntegrationId id() {
        return proposal.id();
    }
}
