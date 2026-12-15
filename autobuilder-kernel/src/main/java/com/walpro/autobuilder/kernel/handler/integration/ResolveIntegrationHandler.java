package com.walpro.autobuilder.kernel.handler.integration;

import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand;
import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand.Resolution;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.event.integration.IntegrationCompleted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationRecovered;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.kernel.verification.IntegrationReceiptVerifier;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Validates exact results and active fencing before reducing publication or recovery. */
public final class ResolveIntegrationHandler implements CommandHandler<ResolveIntegrationCommand> {
    private final IntegrationReceiptVerifier verifier;

    public ResolveIntegrationHandler(IntegrationReceiptVerifier verifier) {
        this.verifier = Objects.requireNonNull(verifier);
    }

    @Override
    public Class<ResolveIntegrationCommand> commandType() {
        return ResolveIntegrationCommand.class;
    }

    @Override
    public KernelDecision handle(ResolveIntegrationCommand command, KernelSnapshot snapshot, DecisionContext context) {
        var proof = command.proof();
        var receipt = proof.receipt();
        var integration = snapshot.integrations().get(receipt.integrationId());
        if (integration == null) {
            return Rejected.of(RejectionCode.INTEGRATION_NOT_FOUND);
        }
        boolean restoring = command.resolution() == Resolution.RESTORE_BASELINE;
        var expectedStatus = restoring ? IntegrationStatus.RECOVERY_REQUIRED : IntegrationStatus.IN_PROGRESS;
        if (integration.status() != expectedStatus) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        if (!context.actor().equals(proof.verifiedBy()) || receipt.executor().equals(proof.verifiedBy())
                || proof.verifiedAt().isBefore(receipt.executedAt())
                || proof.verifiedAt().isAfter(context.decisionTime()) || receipt.executionReport() == null) {
            return Rejected.of(RejectionCode.UNVERIFIED_EXECUTION);
        }

        Map<ArtifactId, Long> tokens = new HashMap<>();
        for (var reservation : integration.reservations()) {
            if (!reservation.equals(snapshot.reservations().get(reservation.artifactId()))) {
                return Rejected.of(RejectionCode.ARTIFACT_RESERVED, "Integration no longer holds the reservation");
            }
            if (!restoring && (!reservation.reservedFor().equals(receipt.executor())
                    || !proof.verifiedAt().isBefore(reservation.expiresAt())
                    || !context.decisionTime().isBefore(reservation.expiresAt()))) {
                return Rejected.of(RejectionCode.UNVERIFIED_EXECUTION);
            }
            tokens.put(reservation.artifactId(), reservation.fencingToken());
        }
        if (!tokens.equals(receipt.fencingTokens())
                || !expectedArtifacts(integration, restoring).equals(receipt.actualResults())) {
            return Rejected.of(RejectionCode.INTEGRATION_RESULT_MISMATCH);
        }
        var invalidBases = ArtifactBaseVersions.validate(integration.proposal().changes().changes(), snapshot);
        if (!invalidBases.isEmpty()) {
            return new Rejected(invalidBases);
        }
        var violations = verifier.verify(command, integration, context);
        if (!violations.isEmpty()) {
            return new Rejected(violations);
        }
        return restoring ? Accepted.of(new IntegrationRecovered(proof)) : Accepted.of(new IntegrationCompleted(proof));
    }

    private Map<ArtifactId, ArtifactReference> expectedArtifacts(Integration integration, boolean restoring) {
        Map<ArtifactId, ArtifactReference> expected = new HashMap<>();
        for (var change : integration.proposal().changes().changes()) {
            switch (change) {
                case ArtifactCreation creation -> {
                    if (!restoring) {
                        expected.put(creation.artifactId(), creation.candidate().reference());
                    }
                }
                case ArtifactModification modification -> expected.put(modification.artifactId(),
                        restoring ? modification.base() : modification.candidate().reference());
                case ArtifactDeletion deletion -> {
                    if (restoring) {
                        expected.put(deletion.artifactId(), deletion.base());
                    }
                }
            }
        }
        return expected;
    }
}
