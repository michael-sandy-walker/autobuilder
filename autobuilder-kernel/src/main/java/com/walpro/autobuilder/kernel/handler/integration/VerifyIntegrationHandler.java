package com.walpro.autobuilder.kernel.handler.integration;

import com.walpro.autobuilder.kernel.command.integration.VerifyIntegrationCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.event.integration.IntegrationVerified;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.kernel.verification.PublishedIntegrationVerifier;

import java.util.Objects;
import java.util.Set;

public final class VerifyIntegrationHandler implements CommandHandler<VerifyIntegrationCommand> {
    private final PublishedIntegrationVerifier verifier;

    public VerifyIntegrationHandler(PublishedIntegrationVerifier verifier) {
        this.verifier = Objects.requireNonNull(verifier);
    }

    @Override
    public Class<VerifyIntegrationCommand> commandType() {
        return VerifyIntegrationCommand.class;
    }

    @Override
    public KernelDecision handle(VerifyIntegrationCommand command, KernelSnapshot snapshot, DecisionContext context) {
        var verification = command.verification();
        var integration = snapshot.integrations().get(verification.integrationId());
        if (integration == null) {
            return Rejected.of(RejectionCode.INTEGRATION_NOT_FOUND);
        }
        if (integration.status() != IntegrationStatus.APPLIED || integration.receipt().isEmpty()) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        var receipt = integration.receipt().get();
        if (!context.actor().equals(verification.verifiedBy())
                || receipt.receipt().executor().equals(verification.verifiedBy())
                || verification.verifiedAt().isBefore(receipt.verifiedAt())
                || verification.verifiedAt().isAfter(context.decisionTime())) {
            return Rejected.of(RejectionCode.UNVERIFIED_EXECUTION);
        }
        if (!verification.verifiedArtifacts().equals(Set.copyOf(integration.resultingArtifacts().values()))
                || verification.verifiedArtifacts().stream().anyMatch(reference ->
                        !snapshot.isCurrentVersion(reference.id(), reference.version()))
                || integration.proposal().changes().changes().stream().anyMatch(change ->
                        change instanceof ArtifactDeletion deletion && snapshot.artifacts().containsKey(deletion.artifactId()))) {
            return Rejected.of(RejectionCode.INTEGRATION_RESULT_MISMATCH);
        }
        if (verification.supportingEvidence().isEmpty()
                || !verification.supportingEvidence().stream().allMatch(snapshot::containsEvidence)) {
            return Rejected.of(RejectionCode.INSUFFICIENT_EVIDENCE);
        }
        var violations = verifier.verify(verification, integration, snapshot);
        return violations.isEmpty() ? Accepted.of(new IntegrationVerified(verification)) : new Rejected(violations);
    }
}
