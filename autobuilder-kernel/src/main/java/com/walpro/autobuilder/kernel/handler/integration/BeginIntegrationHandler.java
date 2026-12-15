package com.walpro.autobuilder.kernel.handler.integration;

import com.walpro.autobuilder.kernel.command.integration.BeginIntegrationCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.integration.ArtifactReservation;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.event.integration.IntegrationStarted;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.kernel.verification.IntegrationProposalVerifier;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Grants an exclusive reservation for each artifact in an independently evaluated synthesis. */
public final class BeginIntegrationHandler implements CommandHandler<BeginIntegrationCommand> {
    private final IntegrationProposalVerifier verifier;

    public BeginIntegrationHandler(IntegrationProposalVerifier verifier) {
        this.verifier = Objects.requireNonNull(verifier);
    }

    @Override
    public Class<BeginIntegrationCommand> commandType() {
        return BeginIntegrationCommand.class;
    }

    @Override
    public KernelDecision handle(BeginIntegrationCommand command, KernelSnapshot snapshot, DecisionContext context) {
        var proposal = command.proposal();
        if (snapshot.integrations().containsKey(proposal.id())) {
            return Rejected.of(RejectionCode.INTEGRATION_ALREADY_EXISTS);
        }
        if (!command.expiresAt().isAfter(context.decisionTime())) {
            return Rejected.of(RejectionCode.INVALID_COMMAND, "Reservation must expire after this decision");
        }
        for (var contributor : proposal.contributors()) {
            var mutation = snapshot.mutations().get(contributor);
            if (mutation == null) {
                return Rejected.of(RejectionCode.MUTATION_NOT_FOUND);
            }
            if (mutation.status() != MutationStatus.ACCEPTED) {
                return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION, "Contributing mutation is not accepted");
            }
        }
        if (!proposal.supportingEvidence().stream().allMatch(snapshot::containsEvidence)) {
            return Rejected.of(RejectionCode.INSUFFICIENT_EVIDENCE);
        }
        if (proposal.standaloneRepair() && proposal.supportingEvidence().stream().map(snapshot.evidence()::get)
                .noneMatch(evidence -> evidence.subject().equals(new EvidenceSubject.IntegrationSubject(proposal.id())))) {
            return Rejected.of(RejectionCode.INSUFFICIENT_EVIDENCE, "A repair requires its own integration evidence");
        }

        var changes = proposal.changes().changes();
        var invalidBases = ArtifactBaseVersions.validate(changes, snapshot);
        if (!invalidBases.isEmpty()) {
            return new Rejected(invalidBases);
        }
        if (changes.stream().anyMatch(change -> snapshot.isReserved(change.artifactId()))) {
            return Rejected.of(RejectionCode.ARTIFACT_RESERVED);
        }
        var violations = verifier.verify(proposal, snapshot, context);
        if (!violations.isEmpty()) {
            return new Rejected(violations);
        }

        long fencingToken = snapshot.revision() + 1;
        var reservations = changes.stream().map(change -> new ArtifactReservation(
                change.artifactId(), proposal.id(), snapshot.currentVersion(change.artifactId()),
                context.actor(), fencingToken, command.expiresAt()
        )).toList();
        return Accepted.of(new IntegrationStarted(new Integration(
                proposal, IntegrationStatus.IN_PROGRESS, reservations, Map.of(), Optional.empty(), Optional.empty()
        )));
    }
}
