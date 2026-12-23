package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.*;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Start;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Finish;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.contract.*;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityExecutionHandlers;
import com.walpro.autobuilder.kernel.handler.mutation.ProposeMutationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class CapabilityLifecycleCommandsTest {
    @TempDir Path directory;
    private final UUID project = UUID.randomUUID();
    private final Instant now = Instant.EPOCH.plusSeconds(10);
    private final ActorId developer = ActorId.random();
    private final ActorId certifier = ActorId.random();
    private final ActorId operator = ActorId.random();
    private final ActorId strategy = ActorId.random();
    private final GoalId goalId = GoalId.random();
    private final CapabilityReference reference = new CapabilityReference(
            new CapabilityId("test", "writer"), new CapabilityVersion("1"));
    private final ArtifactReference implementation = new ArtifactReference(ArtifactId.random(), new ArtifactVersion("1"));
    private final ContentDigest digest = new ContentDigest("sha256", "a".repeat(64));
    private final ContractReference contract = new ContractReference(ContractId.random(), new ContractVersion("1"));
    private final CapabilityDescriptor descriptor = new CapabilityDescriptor(reference, "Write entries",
            Set.of(new CapabilityType("test", "write", 1)), Set.of(), Set.of(new CapabilityContract(contract, contract)),
            Set.of(CandidateWrite.ARTIFACT_WRITE), Optional.of(VerificationProcedure.TASK_REPLAY));
    /** T4-MO: a second version of the same capability. */
    private final CapabilityReference second = new CapabilityReference(
            new CapabilityId("test", "writer"), new CapabilityVersion("2"));
    private final CapabilityDescriptor secondDescriptor = new CapabilityDescriptor(second, "Write entries, again",
            Set.of(new CapabilityType("test", "write", 1)), Set.of(), Set.of(new CapabilityContract(contract, contract)),
            Set.of(CandidateWrite.ARTIFACT_WRITE), Optional.of(VerificationProcedure.TASK_REPLAY));

    @Test
    void promotionRequiresIndependentChecksAndReplaysExpirationAndRevocation() {
        var kernel = kernel();
        assertThat(submit(kernel, developer, metadata -> new Register(metadata, descriptor, implementation, digest)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().capabilities().get(reference).eligibleAt(now)).isFalse();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, UUID.randomUUID(), "approved")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, developer, digest)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, certifier, new ContentDigest("sha256", "b".repeat(64))))
                .isInstanceOf(SubmissionResult.Denied.class);

        assertThat(certify(kernel, certifier, digest)).isInstanceOf(SubmissionResult.Committed.class);
        var certified = kernel.snapshot().capabilities().get(reference);
        var certificate = certified.certification().orElseThrow();
        assertThat(certified.eligibleAt(now)).isFalse();
        assertThat(submit(kernel, certifier, metadata -> new Promote(metadata, reference, certificate.certificationId(), "approved")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, certificate.certificationId(), "approved")))
                .isInstanceOf(SubmissionResult.Committed.class);

        var replayed = kernel();
        assertThat(replayed.snapshot().capabilities().get(reference).eligibleAt(now)).isTrue();
        assertThat(replayed.snapshot().capabilities().get(reference).eligibleAt(now.plusSeconds(90))).isFalse();
        assertThat(replayed.snapshot().evidence().keySet()).containsAll(certificate.certificationEvidence());
        assertThat(submit(replayed, operator, metadata -> new Revoke(metadata, reference, "Withdraw writer")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel().snapshot().capabilities().get(reference).status()).isEqualTo(CapabilityStatus.REVOKED);
        assertThat(certify(replayed, certifier, digest)).isInstanceOf(SubmissionResult.Denied.class);
    }

    @Test
    void aCapabilityThatDoesNotSayHowItIsVerifiedCannotBeCertified() {
        var kernel = kernel();
        var silent = new CapabilityDescriptor(reference, descriptor.description(), descriptor.provides(),
                descriptor.requires(), descriptor.contracts(), descriptor.permissions());
        submit(kernel, developer, metadata -> new Register(metadata, silent, implementation, digest));

        assertThat(certify(kernel, certifier, digest, reference, silent, implementation))
                .isInstanceOfSatisfying(SubmissionResult.Denied.class, denied ->
                        assertThat(denied.toString()).contains("does not declare how it is verified"));
        assertThat(CapabilityDescriptorDigest.of(silent)).as("naming a procedure is part of what is certified")
                .isNotEqualTo(CapabilityDescriptorDigest.of(descriptor));
    }

    @Test
    void aNewVersionNeedsItsOwnCertificateAndPromotionAndSupersedesTheActiveOneUntilRolledBack() {
        var kernel = kernel();
        var later = new ArtifactReference(ArtifactId.random(), new ArtifactVersion("2"));
        var laterDigest = new ContentDigest("sha256", "c".repeat(64));
        submit(kernel, developer, metadata -> new Register(metadata, descriptor, implementation, digest));
        certify(kernel, certifier, digest);
        var first = kernel.snapshot().capabilities().get(reference).certification().orElseThrow().certificationId();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, first, "version 1")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(submit(kernel, developer, metadata -> new Register(metadata, secondDescriptor, later, laterDigest)))
                .isInstanceOf(SubmissionResult.Committed.class);

        // Version 1's certificate and promotion are not version 2's.
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, second, first, "carry it over")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, certifier, laterDigest, second, secondDescriptor, later)).isInstanceOf(SubmissionResult.Committed.class);
        var secondCertificate = kernel.snapshot().capabilities().get(second).certification().orElseThrow().certificationId();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, second, secondCertificate, "version 2")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().capabilities().get(reference).status()).as("superseded").isEqualTo(CapabilityStatus.SUSPENDED);
        assertThat(kernel.snapshot().capabilities().get(reference).eligibleAt(now)).isFalse();
        assertThat(kernel.snapshot().capabilities().get(second).eligibleAt(now)).isTrue();

        // A rollback: the earlier version resumes -- by an independent actor, while its certificate holds.
        assertThat(submit(kernel, certifier, metadata -> new Resume(metadata, reference, "roll back")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, developer, metadata -> new Resume(metadata, reference, "roll back")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submitAt(kernel, operator, now.plusSeconds(90), metadata -> new Resume(metadata, reference, "roll back")))
                .as("its certificate has expired").isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, operator, metadata -> new Resume(metadata, reference, "roll back")))
                .isInstanceOf(SubmissionResult.Committed.class);

        var replayed = kernel();
        assertThat(replayed.snapshot().capabilities().get(reference).status()).isEqualTo(CapabilityStatus.ACTIVE);
        assertThat(replayed.snapshot().capabilities().get(second).status()).isEqualTo(CapabilityStatus.SUSPENDED);
        assertThat(submit(replayed, operator, metadata -> new Suspend(metadata, reference, "withdraw")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(submit(replayed, operator, metadata -> new Suspend(metadata, reference, "again")))
                .as("only an active version is suspended").isInstanceOf(SubmissionResult.Denied.class);
        assertThat(kernel().snapshot().capabilities().values()).noneMatch(registered -> registered.eligibleAt(now));
    }

    @Test
    void promotedExecutorCanOnlyProposeWithinItsLiveGoalAndArtifactGrant() {
        var kernel = kernel();
        var attempt = ExecutionAttemptId.random();
        var allowed = ArtifactId.random();
        var blocked = ArtifactId.random();
        var deadline = now.plusSeconds(60);
        Function<CommandMetadata, KernelCommand> start = metadata -> new Start(metadata, attempt, goalId, reference, new WriteScope.Artifacts(Set.of(allowed)), deadline);
        assertThat(submit(kernel, developer, metadata -> new Register(metadata, descriptor, implementation, digest)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(submit(kernel, strategy, start)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, certifier, digest)).isInstanceOf(SubmissionResult.Committed.class);
        var registered = kernel.snapshot().capabilities().get(reference);
        var certificate = registered.certification().orElseThrow().certificationId();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, certificate, "approved")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(submit(kernel, operator, start)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, strategy, start)).isInstanceOf(SubmissionResult.Committed.class);
        var executor = registered.executor();
        assertThat(propose(kernel, executor, attempt, blocked)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(propose(kernel, operator, attempt, allowed)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(propose(kernel, executor, attempt, allowed)).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(propose(kernel, executor, attempt, allowed)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, strategy, metadata -> new Finish(metadata, attempt, ExecutionStatus.SUCCEEDED, "candidate")))
                .isInstanceOf(SubmissionResult.Committed.class);

        var replayed = kernel();
        assertThat(replayed.snapshot().attempts().get(attempt).status()).isEqualTo(ExecutionStatus.SUCCEEDED);
        assertThat(replayed.snapshot().mutations().values()).singleElement().satisfies(mutation -> {
            assertThat(mutation.goalId()).isEqualTo(goalId);
            assertThat(mutation.proposal().proposer()).isEqualTo(executor);
        });
        var another = ExecutionAttemptId.random();
        assertThat(submit(replayed, strategy, metadata -> new Start(metadata, another, goalId, reference, new WriteScope.Artifacts(Set.of(allowed)), deadline)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(propose(replayed, executor, another, blocked)).as("a listed scope refuses an unlisted artifact")
                .isInstanceOf(SubmissionResult.Denied.class);
        var whole = ExecutionAttemptId.random();
        assertThat(submit(replayed, strategy, metadata -> new Start(metadata, whole, goalId, reference,
                new WriteScope.WholeProject(), deadline))).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(propose(replayed, executor, whole, blocked)).as("a whole-project scope admits any artifact")
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(propose(replayed, operator, whole, ArtifactId.random())).as("but only from the capability's executor")
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(replayed, operator, metadata -> new Revoke(metadata, reference, "Withdraw writer")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(propose(replayed, executor, another, allowed)).isInstanceOf(SubmissionResult.Denied.class);
    }

    @Test
    void aCapabilityThatWritesNothingRunsWithoutTheRightToPropose() {
        var kernel = kernel();
        var answering = new CapabilityDescriptor(reference, "Answers", descriptor.provides(), Set.of(),
                descriptor.contracts(), Set.of(), Optional.of(VerificationProcedure.CONTRACT_TEST));
        promote(kernel, answering);
        var deadline = now.plusSeconds(60);

        assertThat(submit(kernel, strategy, metadata -> new Start(metadata, ExecutionAttemptId.random(), goalId, reference,
                new WriteScope.WholeProject(), deadline))).as("it never asked to write").isInstanceOf(SubmissionResult.Denied.class);
        var attempt = ExecutionAttemptId.random();
        assertThat(submit(kernel, strategy, metadata -> new Start(metadata, attempt, goalId, reference,
                new WriteScope.Nothing(), deadline))).isInstanceOf(SubmissionResult.Committed.class);

        var executor = kernel.snapshot().capabilities().get(reference).executor();
        assertThat(propose(kernel, executor, attempt, ArtifactId.random())).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(kernel.snapshot().authorityGrants().values()).filteredOn(grant -> grant.actor().equals(executor))
                .singleElement().satisfies(grant -> assertThat(grant.permission()).isEqualTo(CapabilityExecutionHandlers.ANSWER));
        assertThat(submit(kernel, strategy, metadata -> new Finish(metadata, attempt, ExecutionStatus.SUCCEEDED, "Plan")))
                .isInstanceOf(SubmissionResult.Committed.class);
    }

    @Test
    void aCapabilityThatWritesIsNotStartedWithoutAScope() {
        var kernel = kernel();
        promote(kernel, descriptor);

        assertThat(submit(kernel, strategy, metadata -> new Start(metadata, ExecutionAttemptId.random(), goalId, reference,
                new WriteScope.Nothing(), now.plusSeconds(60)))).isInstanceOf(SubmissionResult.Denied.class);
    }

    private void promote(KernelSubmissionService kernel, CapabilityDescriptor capability) {
        submit(kernel, developer, metadata -> new Register(metadata, capability, implementation, digest));
        certify(kernel, certifier, digest, reference, capability, implementation);
        var certificate = kernel.snapshot().capabilities().get(reference).certification().orElseThrow().certificationId();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, certificate, "approved")))
                .isInstanceOf(SubmissionResult.Committed.class);
    }

    /**
     * T4-MM: an attempt's grant ends at its deadline. A proposal after it is refused, and the attempt's outcome reported
     * after it is recorded as TIMED_OUT, whatever the orchestrator says.
     */
    @Test
    void anAttemptPastItsDeadlineAdmitsNoProposalAndIsRecordedTimedOut() {
        var kernel = kernel();
        var attempt = ExecutionAttemptId.random();
        var allowed = ArtifactId.random();
        var deadline = now.plusSeconds(60);
        assertThat(submit(kernel, developer, metadata -> new Register(metadata, descriptor, implementation, digest)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(certify(kernel, certifier, digest)).isInstanceOf(SubmissionResult.Committed.class);
        var certificate = kernel.snapshot().capabilities().get(reference).certification().orElseThrow().certificationId();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, certificate, "approved")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(submit(kernel, strategy, metadata -> new Start(metadata, attempt, goalId, reference,
                new WriteScope.Artifacts(Set.of(allowed)), deadline))).isInstanceOf(SubmissionResult.Committed.class);
        var executor = kernel.snapshot().capabilities().get(reference).executor();
        var late = deadline.plusSeconds(1);

        assertThat(proposeAt(kernel, executor, attempt, allowed, late)).as("the grant has expired")
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submitAt(kernel, strategy, late, metadata -> new Finish(metadata, attempt, ExecutionStatus.SUCCEEDED, "late")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().attempts().get(attempt).status()).isEqualTo(ExecutionStatus.TIMED_OUT);
        assertThat(kernel.snapshot().mutations()).isEmpty();
    }

    private SubmissionResult propose(KernelSubmissionService kernel, ActorId actor, ExecutionAttemptId attempt, ArtifactId artifact) {
        return proposeAt(kernel, actor, attempt, artifact, now);
    }

    private SubmissionResult proposeAt(KernelSubmissionService kernel, ActorId actor, ExecutionAttemptId attempt,
                                       ArtifactId artifact, Instant at) {
        var content = new FileContentStore(directory.resolve("content")).store(
                new ByteArrayInputStream("contents".getBytes(StandardCharsets.UTF_8)), "text/plain");
        var candidate = new ArtifactRevision(new ArtifactReference(artifact, new ArtifactVersion("new")), content, Set.of(), actor, now);
        var creation = new ArtifactCreation(new Artifact(artifact, new ArtifactType("test", "source", 1),
                "source", Optional.empty(), Map.of()), candidate);
        return submitAt(kernel, actor, at, metadata -> new ProposeMutationCommand(metadata, MutationId.random(), goalId,
                attempt, new ArtifactChangeSet(List.of(creation)), "candidate"));
    }

    private SubmissionResult certify(KernelSubmissionService kernel, ActorId actor, ContentDigest checked) {
        return certify(kernel, actor, checked, reference, descriptor, implementation);
    }

    private SubmissionResult certify(KernelSubmissionService kernel, ActorId actor, ContentDigest checked,
                                     CapabilityReference reference, CapabilityDescriptor descriptor,
                                     ArtifactReference implementation) {
        var content = new FileContentStore(directory.resolve("content")).store(
                new ByteArrayInputStream("independent test report".getBytes(StandardCharsets.UTF_8)), "text/plain");
        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference), Map.of(implementation.id(), implementation.version()),
                actor, Optional.empty(), content, now);
        return submit(kernel, actor, metadata -> new Certify(metadata, reference, checked,
                CapabilityDescriptorDigest.of(descriptor), report, now.plusSeconds(90)));
    }

    private KernelSubmissionService kernel() {
        var grants = new HashMap<GrantId, AuthorityGrant>();
        var scope = new ResourceScope(Set.of(CapabilityCommandHandlers.resource(reference),
                CapabilityCommandHandlers.resource(second)));
        for (var actor : List.of(developer, certifier, operator)) {
            for (var permission : List.of(CapabilityCommandHandlers.REGISTER, CapabilityCommandHandlers.CERTIFY,
                    CapabilityCommandHandlers.PROMOTE, CapabilityCommandHandlers.REVOKE)) {
                var id = new GrantId(UUID.randomUUID());
                grants.put(id, new AuthorityGrant(id, actor, operator, permission, scope, Instant.EPOCH, Instant.MAX));
            }
        }
        var executionGrant = new GrantId(strategy.value());
        grants.put(executionGrant, new AuthorityGrant(executionGrant, strategy, operator, CapabilityExecutionHandlers.MANAGE_EXECUTION,
                new ResourceScope(Set.of(CapabilityExecutionHandlers.goalResource(goalId))), Instant.EPOCH, Instant.MAX));
        var actors = Map.of(developer, actor(developer), certifier, actor(certifier), operator, actor(operator),
                strategy, new Actor(strategy, "adaptive strategy", ActorType.ORCHESTRATOR, Set.of(), true));
        var goal = new Goal(goalId, Optional.empty(), new GoalSpecification("goal", "write", Set.of(), List.of()),
                List.of(), List.of(), GoalStatus.ACTIVE);
        var state = new KernelSnapshot(0, Map.of(goalId, goal), Set.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of(),
                Map.of(), Map.of(), Map.of(), Map.of(), actors, grants, Set.of());
        var handlers = new ArrayList<>(CapabilityCommandHandlers.all());
        handlers.addAll(CapabilityExecutionHandlers.all());
        handlers.add(new ProposeMutationHandler());
        return new KernelSubmissionService(state, new FileEventJournal(directory.resolve("journal.json")),
                new AuthorityVerifier((command, snapshot) -> CapabilityCommandHandlers.access(command)
                        .or(() -> CapabilityExecutionHandlers.access(command, snapshot))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), handlers);
    }

    private Actor actor(ActorId id) {
        return new Actor(id, id.toString(), ActorType.HUMAN, Set.of(), true);
    }

    private SubmissionResult submit(KernelSubmissionService kernel, ActorId actor,
                                    Function<CommandMetadata, KernelCommand> command) {
        return submitAt(kernel, actor, now, command);
    }

    private SubmissionResult submitAt(KernelSubmissionService kernel, ActorId actor, Instant at,
                                      Function<CommandMetadata, KernelCommand> command) {
        return kernel.submit(command.apply(new CommandMetadata(UUID.randomUUID(), project, null, kernel.snapshot().revision(), at)),
                new AuthorityContext(actor, at, "test"));
    }
}
