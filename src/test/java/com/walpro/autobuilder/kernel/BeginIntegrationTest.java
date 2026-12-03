package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.capability.adapter.CandidateManifestCapture;
import com.walpro.autobuilder.capability.adapter.FencedTreePublisher;
import com.walpro.autobuilder.capability.adapter.FencedTreePublisher.WriteRequest;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.integration.BeginIntegrationCommand;
import com.walpro.autobuilder.kernel.command.integration.ReportIntegrationFailureCommand;
import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand;
import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand.Resolution;
import com.walpro.autobuilder.kernel.command.integration.VerifyIntegrationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactType;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationProposal;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationVerification;
import com.walpro.autobuilder.kernel.domain.integration.ExecutionReceipt;
import com.walpro.autobuilder.kernel.domain.integration.VerifiedExecutionReceipt;
import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.handler.integration.BeginIntegrationHandler;
import com.walpro.autobuilder.kernel.handler.integration.ReportIntegrationFailureHandler;
import com.walpro.autobuilder.kernel.handler.integration.ResolveIntegrationHandler;
import com.walpro.autobuilder.kernel.handler.integration.VerifyIntegrationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.kernel.verification.IntegrationReceiptVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BeginIntegrationTest {
    @TempDir
    Path directory;

    private final ActorId actor = ActorId.random();
    private final ActorId reviewer = ActorId.random();
    private final Instant time = Instant.EPOCH.plusSeconds(10);
    private final AuthorityContext authority = new AuthorityContext(actor, time, "test session");
    private final AuthorityContext reviewAuthority = new AuthorityContext(reviewer, time.plusSeconds(5), "review session");
    private final GoalId goal = GoalId.random();
    private final MutationId first = MutationId.random();
    private final MutationId second = MutationId.random();
    private final MutationId other = MutationId.random();
    private final EvidenceId evidenceId = EvidenceId.random();

    @Test
    void reservesExactSynthesisAcrossReopenAndRejectsAnOverlappingProposal() {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId)
        );
        var kernel = kernel(fixture.seed(), true);
        var command = command(0, proposal);

        assertThat(kernel.submit(command, authority)).isInstanceOf(SubmissionResult.Committed.class);
        var reopened = kernel(fixture.seed(), true);
        var state = reopened.snapshot();
        assertThat(state.integrations().get(proposal.id()).proposal()).isEqualTo(proposal);
        assertThat(state.mutations().get(first).status()).isEqualTo(MutationStatus.INTEGRATING);
        assertThat(state.mutations().get(second).status()).isEqualTo(MutationStatus.INTEGRATING);
        assertThat(state.hasPendingIntegrations(goal)).isTrue();
        assertThat(state.reservations().values()).hasSize(2).allSatisfy(reservation -> {
            assertThat(reservation.integrationId()).isEqualTo(proposal.id());
            assertThat(reservation.fencingToken()).isEqualTo(1);
        });
        assertThat(state.artifacts()).isEqualTo(fixture.seed().artifacts());
        assertThat(((SubmissionResult.Committed) reopened.submit(command, authority)).duplicate()).isTrue();

        var overlap = new IntegrationProposal(IntegrationId.random(), Set.of(other), fixture.changes(), Set.of(evidenceId));
        assertThat(rejection(reopened.submit(command(1, overlap), authority))).isEqualTo(RejectionCode.ARTIFACT_RESERVED);
        assertThat(reopened.snapshot()).isEqualTo(state);
    }

    @Test
    void refusesToReserveAnUnverifiedSynthesisDespiteAcceptedContributors() {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId)
        );
        var kernel = kernel(fixture.seed(), false);

        assertThat(rejection(kernel.submit(command(0, proposal), authority))).isEqualTo(RejectionCode.INSUFFICIENT_EVIDENCE);
        assertThat(kernel.snapshot()).isEqualTo(fixture.seed());
    }

    @Test
    void publishesOnlyTheExactIndependentlyVerifiedResult() {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId));
        var kernel = kernel(fixture.seed(), true);
        assertThat(kernel.submit(command(0, proposal), authority)).isInstanceOf(SubmissionResult.Committed.class);
        var staged = kernel.snapshot();
        var expected = new HashMap<ArtifactId, ArtifactReference>();
        for (var change : proposal.changes().changes()) {
            switch (change) {
                case ArtifactCreation creation -> expected.put(creation.artifactId(), creation.candidate().reference());
                case ArtifactModification modification ->
                        expected.put(modification.artifactId(), modification.candidate().reference());
                default -> throw new AssertionError("Unexpected change");
            }
        }

        var different = receipt(staged, proposal.id(), Map.of(), reviewer);
        assertThat(rejection(kernel.submit(new ResolveIntegrationCommand(metadata(1), different,
                Resolution.PUBLISH_SYNTHESIS), reviewAuthority))).isEqualTo(RejectionCode.INTEGRATION_RESULT_MISMATCH);
        var selfVerified = receipt(staged, proposal.id(), expected, actor);
        assertThat(rejection(kernel.submit(new ResolveIntegrationCommand(metadata(1), selfVerified,
                Resolution.PUBLISH_SYNTHESIS), authority))).isEqualTo(RejectionCode.UNVERIFIED_EXECUTION);
        assertThat(kernel.snapshot()).isEqualTo(staged);

        var proof = receipt(staged, proposal.id(), expected, reviewer);
        var confirmation = new ResolveIntegrationCommand(metadata(1), proof, Resolution.PUBLISH_SYNTHESIS);
        assertThat(kernel.submit(confirmation, reviewAuthority)).isInstanceOf(SubmissionResult.Committed.class);
        var published = kernel(fixture.seed(), true).snapshot();
        assertThat(published.integrations().get(proposal.id()).receipt()).contains(proof);
        assertThat(published.reservations()).isEmpty();
        assertThat(published.mutations().get(first).status()).isEqualTo(MutationStatus.APPLIED);
        expected.forEach((id, reference) ->
                assertThat(published.artifacts().get(id).currentReference()).contains(reference));
        assertThat(published.hasPendingIntegrations(goal)).isTrue();

        var missingRevision = new IntegrationVerification(proposal.id(), reviewer, proof.verifier(),
                Set.of(), Set.of(evidenceId), time);
        assertThat(rejection(kernel.submit(new VerifyIntegrationCommand(metadata(2), missingRevision),
                reviewAuthority))).isEqualTo(RejectionCode.INTEGRATION_RESULT_MISMATCH);
        var verification = new IntegrationVerification(proposal.id(), reviewer, proof.verifier(),
                Set.copyOf(expected.values()), Set.of(evidenceId), time);
        assertThat(kernel.submit(new VerifyIntegrationCommand(metadata(2), verification), reviewAuthority))
                .isInstanceOf(SubmissionResult.Committed.class);
        var verified = kernel(fixture.seed(), true).snapshot();
        assertThat(verified.integrations().get(proposal.id()).verification()).contains(verification);
        assertThat(verified.mutations().get(first).status()).isEqualTo(MutationStatus.VERIFIED);
        assertThat(verified.hasPendingIntegrations(goal)).isFalse();
    }

    @Test
    void uncertainWritesHoldReservationsUntilBaselineRecoveryIsVerified() {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId));
        var kernel = kernel(fixture.seed(), true);
        assertThat(kernel.submit(command(0, proposal), authority)).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.submit(new ReportIntegrationFailureCommand(metadata(1), proposal.id(), "partial write"),
                authority)).isInstanceOf(SubmissionResult.Committed.class);
        var reopened = kernel(fixture.seed(), true);
        var failed = reopened.snapshot();
        assertThat(failed.integrations().get(proposal.id()).status()).isEqualTo(IntegrationStatus.RECOVERY_REQUIRED);
        assertThat(failed.reservations()).hasSize(2);
        assertThat(failed.artifacts()).isEqualTo(fixture.seed().artifacts());

        var prior = new HashMap<ArtifactId, ArtifactReference>();
        fixture.seed().artifacts().forEach((id, file) -> prior.put(id, file.currentReference().orElseThrow()));
        var proof = receipt(failed, proposal.id(), prior, reviewer);
        assertThat(reopened.submit(new ResolveIntegrationCommand(metadata(2), proof, Resolution.RESTORE_BASELINE),
                reviewAuthority)).isInstanceOf(SubmissionResult.Committed.class);
        var restored = kernel(fixture.seed(), true).snapshot();
        assertThat(restored.reservations()).isEmpty();
        assertThat(restored.artifacts()).isEqualTo(fixture.seed().artifacts());
        assertThat(restored.integrations().get(proposal.id()).status()).isEqualTo(IntegrationStatus.ABORTED);
        assertThat(restored.mutations().get(first).status()).isEqualTo(MutationStatus.ACCEPTED);
    }

    @Test
    void publisherChecksIdentityTokenAndExpiryBeforeTouchingTheTree() throws Exception {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId));
        var kernel = kernel(fixture.seed(), true);
        assertThat(kernel.submit(command(0, proposal), authority)).isInstanceOf(SubmissionResult.Committed.class);
        var request = writeRequest(kernel.snapshot(), proposal.id(), fixture.baseline());
        var output = Files.createDirectory(directory.resolve("output"));
        Files.write(output.resolve("file"), new byte[]{0});

        var publisher = publisher(fixture, output, time);
        assertThatThrownBy(() -> publisher.publish(new WriteRequest(
                proposal.id(), reviewer, request.tokens(), request.baselines())))
                .isInstanceOf(IOException.class).hasMessageContaining("Stale or foreign");
        var oldTokens = new HashMap<>(request.tokens());
        oldTokens.replaceAll((id, token) -> token - 1);
        assertThatThrownBy(() -> publisher.publish(new WriteRequest(
                proposal.id(), actor, oldTokens, request.baselines())))
                .isInstanceOf(IOException.class).hasMessageContaining("Stale or foreign");
        assertThatThrownBy(() -> publisher(fixture, output, time.plusSeconds(60)).publish(request))
                .isInstanceOf(IOException.class).hasMessageContaining("expired");
        assertThat(Files.readAllBytes(output.resolve("file"))).containsExactly(0);
        assertThat(output.resolve("new")).doesNotExist();

        var receipt = publisher.publish(request);
        assertThat(receipt.actualResults()).hasSize(2);
        assertThat(Files.readAllBytes(output.resolve("file"))).containsExactly(3);
        assertThat(Files.readAllBytes(output.resolve("new"))).containsExactly(4);
        assertThat(publisher.publish(request).actualResults()).isEqualTo(receipt.actualResults());
        publisher.corroborate(request, receipt, false);

        var altered = new ExecutionReceipt(UUID.randomUUID(), receipt.integrationId(), receipt.executor(),
                receipt.fencingTokens(), receipt.actualResults(), receipt.executionReport(), receipt.executedAt());
        assertThatThrownBy(() -> publisher.corroborate(request, altered, false))
                .isInstanceOf(IOException.class).hasMessageContaining("Execution report differs");
        Files.write(output.resolve("new"), new byte[]{5});
        assertThatThrownBy(() -> publisher.corroborate(request, receipt, false))
                .isInstanceOf(IOException.class).hasMessageContaining("Publication bytes differ");
        assertThat(Files.readAllBytes(output.resolve("new"))).containsExactly(5);
    }

    @Test
    void publisherRecoversAPartialWriteOnlyAfterTheKernelFencesTheNormalWriter() throws Exception {
        var fixture = fixture();
        var proposal = new IntegrationProposal(
                IntegrationId.random(), Set.of(first, second), fixture.changes(), Set.of(evidenceId));
        var kernel = kernel(fixture.seed(), true);
        assertThat(kernel.submit(command(0, proposal), authority)).isInstanceOf(SubmissionResult.Committed.class);
        var request = writeRequest(kernel.snapshot(), proposal.id(), fixture.baseline());
        var output = Files.createDirectory(directory.resolve("output"));
        Files.write(output.resolve("file"), new byte[]{0});

        var creation = (ArtifactCreation) proposal.changes().changes().getLast();
        Files.delete(directory.resolve("content").resolve(creation.candidate().content().digest().value()));
        var publisher = publisher(fixture, output, time);
        assertThatThrownBy(() -> publisher.publish(request)).isInstanceOf(IOException.class);
        assertThat(Files.readAllBytes(output.resolve("file"))).containsExactly(3);
        assertThat(output.resolve("new")).doesNotExist();
        assertThatThrownBy(() -> publisher.restoreBaseline(request)).isInstanceOf(IOException.class);

        assertThat(kernel.submit(new ReportIntegrationFailureCommand(metadata(1), proposal.id(), "partial write"),
                authority)).isInstanceOf(SubmissionResult.Committed.class);
        var restarted = publisher(fixture, output, time.plusSeconds(61));
        assertThatThrownBy(() -> restarted.publish(request)).isInstanceOf(IOException.class);
        var recovered = restarted.restoreBaseline(request);
        assertThat(recovered.actualResults()).containsOnlyKeys(fixture.baseline().reference().id());
        assertThat(Files.readAllBytes(output.resolve("file"))).containsExactly(0);
        assertThat(kernel.snapshot().reservations()).hasSize(2);
        var proof = new VerifiedExecutionReceipt(recovered, reviewer,
                new CapabilityReference(new CapabilityId("test", "verifier"), new CapabilityVersion("1")),
                recovered.executedAt());
        var verifier = kernel(fixture.seed(), true, (command, integration, context) -> {
            try {
                restarted.corroborate(request, command.proof().receipt(), true);
                return List.of();
            } catch (IOException e) {
                return List.of(new Violation(RejectionCode.UNVERIFIED_EXECUTION, e.getMessage(), Map.of()));
            }
        });
        assertThat(verifier.submit(new ResolveIntegrationCommand(metadata(2), proof, Resolution.RESTORE_BASELINE),
                new AuthorityContext(reviewer, recovered.executedAt(), "recovery review")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().reservations()).isEmpty();
        assertThatThrownBy(() -> restarted.restoreBaseline(request)).isInstanceOf(IOException.class);
    }

    private WriteRequest writeRequest(KernelSnapshot snapshot, IntegrationId id, ArtifactRevision baseline) {
        var tokens = new HashMap<ArtifactId, Long>();
        snapshot.reservations().forEach((artifact, reservation) -> tokens.put(artifact, reservation.fencingToken()));
        return new WriteRequest(id, actor, tokens, Map.of(baseline.reference().id(), baseline));
    }

    private FencedTreePublisher publisher(Fixture fixture, Path output, Instant at) {
        return new FencedTreePublisher(output, new FileEventJournal(directory.resolve("journal.json")),
                fixture.seed(), new FileContentStore(directory.resolve("content")), Clock.fixed(at, ZoneOffset.UTC));
    }

    private VerifiedExecutionReceipt receipt(
            KernelSnapshot snapshot, IntegrationId id, Map<ArtifactId, ArtifactReference> results, ActorId verifier
    ) {
        var tokens = new HashMap<ArtifactId, Long>();
        snapshot.reservations().forEach((artifact, reservation) -> tokens.put(artifact, reservation.fencingToken()));
        var receipt = new ExecutionReceipt(UUID.randomUUID(), id, actor, tokens, results,
                snapshot.evidence().get(evidenceId).payload(), time);
        return new VerifiedExecutionReceipt(receipt, verifier,
                new CapabilityReference(new CapabilityId("test", "verifier"), new CapabilityVersion("1")), time);
    }

    private KernelSubmissionService kernel(KernelSnapshot seed, boolean verified) {
        return kernel(seed, verified, (command, integration, context) -> List.of());
    }

    private KernelSubmissionService kernel(
            KernelSnapshot seed, boolean verified, IntegrationReceiptVerifier receiptVerifier
    ) {
        var grant = seed.authorityGrants().values().iterator().next();
        var resource = grant.scope().resources().iterator().next();
        return new KernelSubmissionService(seed, new FileEventJournal(directory.resolve("journal.json")),
                new AuthorityVerifier((command, snapshot) ->
                        Optional.of(List.of(new AccessRequirement(grant.permission(), resource)))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()),
                List.of(new BeginIntegrationHandler((proposal, snapshot, context) -> verified ? List.of()
                                : List.of(new Violation(RejectionCode.INSUFFICIENT_EVIDENCE, "Synthesis not verified", Map.of()))),
                        new ReportIntegrationFailureHandler(),
                        new ResolveIntegrationHandler(receiptVerifier),
                        new VerifyIntegrationHandler((verification, integration, snapshot) -> List.of())));
    }

    private Fixture fixture() {
        var project = UUID.randomUUID();
        var capture = new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));
        var baseline = capture.captureBaseline(project, "file", new byte[]{0}, actor, time);
        var before = Map.of("file", baseline);
        var artifact = new Artifact(baseline.reference().id(), new ArtifactType("test", "file", 1),
                "file", Optional.of(baseline.reference().version()), Map.of());
        var firstChanges = capture.capture(project, before, Map.of("file", new byte[]{1}), actor, time).orElseThrow();
        var secondChanges = capture.capture(project, before, Map.of("file", new byte[]{2}), actor, time).orElseThrow();
        var synthesis = capture.capture(project, before, Map.of("file", new byte[]{3}, "new", new byte[]{4}), actor, time)
                .orElseThrow();
        var evidence = new Evidence(evidenceId, new EvidenceType("test", "report", 1),
                new EvidenceSubject.GoalSubject(goal), Map.of(), actor, Optional.empty(), baseline.content(), time);
        var grantId = GrantId.random();
        var grant = new AuthorityGrant(grantId, actor, actor, new Permission("test", "integrate"),
                new ResourceScope(Set.of(new ResourceReference("test", "project"))), Instant.EPOCH, Instant.MAX);
        var reviewGrantId = GrantId.random();
        var reviewGrant = new AuthorityGrant(reviewGrantId, reviewer, actor, grant.permission(),
                grant.scope(), Instant.EPOCH, Instant.MAX);
        var seed = new KernelSnapshot(0, Map.of(), Set.of(), Map.of(artifact.id(), artifact),
                Map.of(first, accepted(first, firstChanges), second, accepted(second, secondChanges),
                        other, accepted(other, firstChanges)),
                Map.of(evidenceId, evidence), List.of(), List.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(actor, new Actor(actor, "executor", ActorType.SERVICE, Set.of(), true),
                        reviewer, new Actor(reviewer, "reviewer", ActorType.SERVICE, Set.of(), true)),
                Map.of(grantId, grant, reviewGrantId, reviewGrant), Set.of());
        return new Fixture(seed, synthesis, baseline);
    }

    private Mutation accepted(MutationId id, ArtifactChangeSet changes) {
        var proposal = new MutationProposal(id, goal, ExecutionAttemptId.random(), actor, changes, "candidate", time);
        return new Mutation(proposal, MutationStatus.ACCEPTED, Optional.of(
                new MutationAcceptance(actor, Set.of(evidenceId), Set.of(), "accepted", time)
        ));
    }

    private BeginIntegrationCommand command(long revision, IntegrationProposal proposal) {
        return new BeginIntegrationCommand(metadata(revision), proposal, time.plusSeconds(60));
    }

    private CommandMetadata metadata(long revision) {
        return new CommandMetadata(UUID.randomUUID(), UUID.randomUUID(), null, revision, time);
    }

    private RejectionCode rejection(SubmissionResult result) {
        return ((SubmissionResult.Denied) result).rejection().code();
    }

    private record Fixture(KernelSnapshot seed, ArtifactChangeSet changes, ArtifactRevision baseline) {}
}
