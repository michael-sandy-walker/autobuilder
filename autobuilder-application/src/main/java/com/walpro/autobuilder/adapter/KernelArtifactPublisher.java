package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeWorkspace;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.integration.BeginIntegrationCommand;
import com.walpro.autobuilder.kernel.command.integration.ReportIntegrationFailureCommand;
import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand;
import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand.Resolution;
import com.walpro.autobuilder.kernel.command.integration.VerifyIntegrationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.ResourceReference;
import com.walpro.autobuilder.kernel.domain.authority.ResourceScope;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationProposal;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationVerification;
import com.walpro.autobuilder.kernel.domain.integration.VerifiedExecutionReceipt;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded;
import com.walpro.autobuilder.kernel.handler.integration.BeginIntegrationHandler;
import com.walpro.autobuilder.kernel.handler.integration.ReportIntegrationFailureHandler;
import com.walpro.autobuilder.kernel.handler.integration.ResolveIntegrationHandler;
import com.walpro.autobuilder.kernel.handler.integration.VerifyIntegrationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.util.HashingUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.walpro.autobuilder.run.build.VerifiedTree;
/** Publishes a tree that passed its staged gate and recovers abandoned reservations on reopen. */
@Component
@Slf4j
public final class KernelArtifactPublisher implements com.walpro.autobuilder.build.RepairPublisher {
    private static final Permission EXECUTE = new Permission("autobuilder", "execute-publication");
    private static final Permission VERIFY = new Permission("autobuilder", "verify-publication");
    private static final EvidenceType STAGED = new EvidenceType("autobuilder", "staged-tree-build", 1);
    private static final EvidenceType READBACK = new EvidenceType("autobuilder", "published-tree-readback", 1);
    private static final CapabilityReference VERIFIER = new CapabilityReference(
            new CapabilityId("autobuilder", "artifact-publication-verifier"), new CapabilityVersion("1"));

    private final ProjectKernel project;
    private final FileService files;
    private final FileRoleClassifier roles;
    private final JournalContributors contributors;
    private final Clock clock = Clock.systemUTC();
    private final com.fasterxml.jackson.databind.ObjectMapper json = KernelPersistenceJson.createMapper();

    public KernelArtifactPublisher(ProjectKernel project, FileService files, FileRoleClassifier roles,
                                   JournalContributors contributors) {
        this.project = project;
        this.files = files;
        this.roles = roles;
        this.contributors = contributors;
    }

    public void publishMerge(Path output, VerifiedTree tree, MergeRecorder.Staged staged,
                             MergeRecorder.Manifest manifest) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var transaction = new Transaction(journal, output);
            var witness = contributors.match(staged, manifest);
            if (!witness.unmatched().isEmpty() || !witness.matched().keySet().equals(staged.contributingCycles())
                    || witness.matched().isEmpty() || !manifest.baseline().equals(tree.baseline())) {
                throw new IOException("Staged merge lacks a complete accepted contributor witness");
            }
            var accepted = witness.matched().values().stream().map(JournalContributors.AcceptedContribution::mutation)
                    .collect(Collectors.toUnmodifiableSet());
            transaction.publish(new IntegrationId(staged.id()), tree, accepted);
            return null;
        });
    }

    @Override
    public void publishRepair(Path output, VerifiedTree tree) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            new Transaction(journal, output).publish(IntegrationId.random(), tree, Set.of());
            return null;
        });
    }

    /** The gate an import publishes under: it lands without a build, pending until the operator keeps it. */
    public static final String IMPORT_GATE = "project-import";

    /**
     * T4-MH slice 16: an import's change to the project's files -- landing it, placing a held file decided for it, or
     * cancelling it. An import has always landed without a build: it is pending until the operator keeps it, and that
     * keep is the decision, so the publication records that no build was run instead of requiring one. It is fenced and
     * journaled like any other, so an interrupted one is restored on reopen.
     */
    public void publishImport(Path output, Map<String, String> writes, Set<String> deletions) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var baseline = CompileProbeWorkspace.inputDigests(output, roles);
            var removed = deletions.stream().filter(baseline::containsKey).collect(Collectors.toUnmodifiableSet());
            var inputs = new HashMap<>(baseline);
            removed.forEach(inputs::remove);
            writes.forEach((path, text) -> inputs.put(path, HashingUtils.hashBytesSha256(text.getBytes(UTF_8))));
            if (inputs.equals(baseline)) return null;
            var unbuilt = BuildOutcome.skipped("an import lands without a build; keeping it is the operator's decision");
            new Transaction(journal, output).publish(IntegrationId.random(),
                    new VerifiedTree(IMPORT_GATE, unbuilt, baseline, inputs, writes, removed), Set.of());
            return null;
        });
    }

    /** The gate a checkpoint restore publishes under: files the journal published once already. */
    public static final String RESTORE_GATE = "checkpoint-restore";

    /**
     * T4-KO: puts back the files the journal had published at {@code revision}, read from {@code tree} (a checkpoint's
     * copy), as one fenced publication: the history stays, and an interrupted one is rolled back on reopen like any
     * other. Refused unless {@code tree} holds exactly those files; nothing is published when the live tree already
     * does. Files are text, as in every publication.
     */
    public void publishRestore(Path output, Path tree, long revision) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var inputs = CompileProbeWorkspace.inputDigests(tree, roles);
            if (!inputs.equals(project.publishedDigestsAt(revision))) {
                throw new IOException("The checkpoint's files are not the ones the journal published at revision " + revision);
            }
            var baseline = CompileProbeWorkspace.inputDigests(output, roles);
            if (inputs.equals(baseline)) return null;
            var writes = new HashMap<String, String>();
            for (var entry : inputs.entrySet()) {
                if (!entry.getValue().equals(baseline.get(entry.getKey()))) {
                    writes.put(entry.getKey(), Files.readString(tree.resolve(entry.getKey()), UTF_8));
                }
            }
            var removed = baseline.keySet().stream().filter(path -> !inputs.containsKey(path))
                    .collect(Collectors.toUnmodifiableSet());
            var unbuilt = BuildOutcome.skipped("a restore puts back files the journal published at revision " + revision
                    + "; they passed their gate then");
            new Transaction(journal, output).publish(IntegrationId.random(),
                    new VerifiedTree(RESTORE_GATE, unbuilt, baseline, inputs, writes, removed), Set.of());
            return null;
        });
    }

    public boolean hasJournal() throws IOException {
        return !project.journal().readAfter(0, 1).isEmpty();
    }

    /** T4-KO: the revision the project journal has committed, or null while the project has no journal. */
    public Long committedRevision() throws IOException {
        return hasJournal() ? project.committedRevision() : null;
    }

    /**
     * T4-KO: the published files at {@code revision}, by path -> content digest -- what a checkpoint bound to that
     * revision must hold. Fails when the journal never committed that revision or belongs to another project.
     */
    public Map<String, String> publishedInputsAt(long revision) throws IOException {
        return project.publishedDigestsAt(revision);
    }

    /** T4-KO: a tree's files as publication counts them, by path -> content digest (build output left out). */
    public Map<String, String> treeInputs(Path tree) throws IOException {
        return CompileProbeWorkspace.inputDigests(tree, roles);
    }

    public boolean hasUnverifiedPublication() throws IOException {
        return hasJournal() && project.view().state().integrations().values().stream().anyMatch(KernelArtifactPublisher::pending);
    }

    public boolean ownsPublishedPath(String path) throws IOException {
        if (path == null || !hasJournal()) return false;
        var target = files.resolveSecurePath(path);
        var output = files.resolveSecurePath("output");
        if (target.startsWith(output)) return true;
        // An existing parent can be an alias into output even when the file is new.
        for (var ancestor = target; ancestor != null; ancestor = ancestor.getParent()) {
            if (Files.exists(ancestor)) return ancestor.toRealPath().startsWith(output);
        }
        return false;
    }

    public void initialize(GoalView root, String specification, List<? extends GoalView> goals) throws IOException {
        if (root != null && specification != null && !specification.isBlank()) {
            project.open(root.getId(), specification, goals);
        }
    }

    /** A publisher holds this lock from reservation through verification. Reopening it fences an abandoned write. */
    public void recover() throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            if (journal.readAfter(0, 1).isEmpty()) return null;
            var transaction = new Transaction(journal, files.resolveSecurePath("output"));
            for (var pending : transaction.kernel.snapshot().integrations().values()) {
                switch (pending.status()) {
                    case IN_PROGRESS, RECOVERY_REQUIRED -> transaction.restore(pending.id(), "Interrupted publication");
                    case APPLIED -> transaction.verifyPublished(pending.id());
                    default -> { }
                }
            }
            return null;
        });
    }

    /**
     * T4-MN: the evolution cycles whose candidate the journal records as published and verified -- what the goal
     * explorer shows as merged (the copy in {@code mutations/<cycle>/meta.json} is no longer written).
     */
    public Set<String> publishedCycles() throws IOException {
        if (!hasJournal()) return Set.of();
        var view = project.view();
        var cycles = new HashSet<String>();
        for (var observation : view.observations().values()) {
            var mutation = view.state().mutations().get(observation.proposal().id());
            if (mutation != null && mutation.status() == MutationStatus.VERIFIED) cycles.add(observation.legacyCycle());
        }
        return cycles;
    }

    private record StagedBuild(String gate, BuildOutcome build, Map<String, String> baseline, Map<String, String> inputs,
                               ArtifactChangeSet changes) {}

    private record Readback(Map<String, String> inputs) {}

    private final class Transaction {
        private final FileEventJournal journal;
        private final Path output;
        private final UUID projectId;
        private final ActorId writer;
        private final ActorId verifier;
        private final ResourceReference resource;
        private final ArtifactStore content;
        private final FencedTreePublisher publisher;
        private final KernelSubmissionService kernel;

        private Transaction(FileEventJournal journal, Path output) throws IOException {
            this.journal = journal;
            this.output = output.toAbsolutePath().normalize();
            if (!this.output.equals(files.resolveSecurePath("output"))) {
                throw new IOException("Publication must target this project's output directory");
            }
            CompileProbeWorkspace.validatePath(files.getRootDir().toString(), "output");
            projectId = project.view().projectId();
            writer = new ActorId(scopedId(projectId, "actor", EXECUTE.operation()));
            verifier = new ActorId(scopedId(projectId, "actor", VERIFY.operation()));
            resource = new ResourceReference("project-artifacts", projectId.toString());
            content = project.contentStore();
            publisher = new FencedTreePublisher(this.output, journal, KernelSnapshot.empty(), content, clock);
            kernel = new KernelSubmissionService(KernelSnapshot.empty(), journal, new AuthorityVerifier((command, revision) ->
                    Optional.of(List.of(new AccessRequirement(
                            command instanceof BeginIntegrationCommand || command instanceof ReportIntegrationFailureCommand
                                    ? EXECUTE : VERIFY, resource)))),
                    new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), List.of(
                    new BeginIntegrationHandler((proposal, snapshot, context) -> check(RejectionCode.INSUFFICIENT_EVIDENCE,
                            () -> stagedProof(proposal, snapshot))),
                    new ReportIntegrationFailureHandler(),
                    new ResolveIntegrationHandler((command, integration, context) -> check(RejectionCode.UNVERIFIED_EXECUTION, () -> {
                        boolean restoring = command.resolution() == Resolution.RESTORE_BASELINE;
                        publisher.corroborate(request(integration), command.proof().receipt(), restoring);
                        var build = stagedProof(integration.proposal(), kernelState());
                        requireInputs(restoring ? build.baseline() : build.inputs());
                    })),
                    new VerifyIntegrationHandler((verification, integration, snapshot) -> check(RejectionCode.INSUFFICIENT_EVIDENCE, () -> {
                        var readback = readEvidence(integration.id(), verification.supportingEvidence(), snapshot,
                                READBACK, integration.proposal().changes(), Readback.class);
                        var build = stagedProof(integration.proposal(), snapshot);
                        if (!readback.inputs().equals(build.inputs())) throw new IOException("Readback differs from the verified stage");
                        requireInputs(readback.inputs());
                    }))));
        }

        private KernelSnapshot kernelState() throws IOException {
            return project.view().state();
        }

        private void publish(IntegrationId id, VerifiedTree tree, Set<MutationId> accepted) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Interrupted before publication");
            var view = project.view();
            if (view.state().integrations().values().stream().anyMatch(KernelArtifactPublisher::pending)) {
                throw new IOException("A previous publication requires recovery");
            }
            var build = capture(tree, view);
            var evidence = evidence(id, STAGED, build.changes(), build);
            appendEvidence(evidence);
            var proposal = new IntegrationProposal(id, accepted, build.changes(), Set.of(evidence.id()), accepted.isEmpty());
            submit(writer, new BeginIntegrationCommand(metadata(id, "begin"), proposal, clock.instant().plusSeconds(120)));
            try {
                resolve(id, false);
                verifyPublished(id);
            } catch (IOException | RuntimeException failure) {
                if (!Thread.currentThread().isInterrupted()) {
                    try {
                        var status = kernel.snapshot().integrations().get(id).status();
                        if (status == IntegrationStatus.IN_PROGRESS || status == IntegrationStatus.RECOVERY_REQUIRED) {
                            restore(id, failure.toString());
                        }
                    } catch (IOException | RuntimeException recoveryFailure) {
                        failure.addSuppressed(recoveryFailure);
                    }
                }
                throw failure;
            }
        }

        private StagedBuild capture(VerifiedTree tree, JournalView view) throws IOException {
            requireInputs(tree.baseline());
            var revisions = view.publishedRevisions();
            var known = new HashMap<String, String>();
            view.state().artifacts().forEach((id, artifact) ->
                    known.put(artifact.name(), revisions.get(id).content().digest().value()));
            if (!known.equals(tree.baseline())) throw new IOException("Live baseline differs from the project journal");
            var paths = new HashSet<>(tree.baseline().keySet());
            paths.addAll(tree.inputs().keySet());
            paths.removeIf(path -> java.util.Objects.equals(tree.baseline().get(path), tree.inputs().get(path)));
            var edits = new HashSet<>(tree.writes().keySet());
            if (!java.util.Collections.disjoint(edits, tree.deletions())) throw new IOException("Publication writes and deletes a path");
            edits.addAll(tree.deletions());
            // Synthesis can also carry a byte-identical write. It has no artifact change.
            if (!edits.containsAll(paths)) throw new IOException("Verified tree includes an unaccounted change");
            var capture = new CandidateManifestCapture(content);
            var before = new HashMap<String, ArtifactRevision>();
            var after = new HashMap<String, byte[]>();
            for (var path : edits) {
                var previous = revisions.get(capture.artifactId(projectId, path));
                if (previous != null) before.put(path, previous);
                if (tree.writes().containsKey(path)) {
                    var bytes = tree.writes().get(path).getBytes(UTF_8);
                    if (!HashingUtils.hashBytesSha256(bytes).equals(tree.inputs().get(path))) {
                        throw new IOException("Staged content differs from verified inputs at " + path);
                    }
                    after.put(path, bytes);
                } else if (tree.inputs().containsKey(path)) {
                    throw new IOException("Staged deletion was present during verification at " + path);
                }
            }
            var changes = capture.capture(projectId, before, after, writer, clock.instant())
                    .orElseThrow(() -> new IOException("Verified publication has no artifact changes"));
            return new StagedBuild(tree.gate(), tree.build(), tree.baseline(), tree.inputs(), changes);
        }

        private void restore(IntegrationId id, String reason) throws IOException {
            if (kernel.snapshot().integrations().get(id).status() == IntegrationStatus.IN_PROGRESS) {
                submit(writer, new ReportIntegrationFailureCommand(metadata(id, "report"), id, reason));
            }
            resolve(id, true);
        }

        private void resolve(IntegrationId id, boolean restoring) throws IOException {
            var request = request(kernel.snapshot().integrations().get(id));
            var receipt = restoring ? publisher.restoreBaseline(request) : publisher.publish(request);
            var proof = new VerifiedExecutionReceipt(receipt, verifier, VERIFIER, clock.instant());
            submit(verifier, new ResolveIntegrationCommand(metadata(id, restoring ? "restore" : "resolve"), proof,
                    restoring ? Resolution.RESTORE_BASELINE : Resolution.PUBLISH_SYNTHESIS));
        }

        private void verifyPublished(IntegrationId id) throws IOException {
            var snapshot = kernel.snapshot();
            var integration = snapshot.integrations().get(id);
            var build = stagedProof(integration.proposal(), snapshot);
            var readback = CompileProbeWorkspace.inputDigests(output, roles);
            if (!build.inputs().equals(readback)) throw new IOException("Published inputs differ from the verified stage");
            var evidence = evidence(id, READBACK, build.changes(), new Readback(readback));
            appendEvidence(evidence);
            var proof = new IntegrationVerification(id, verifier, VERIFIER, Set.copyOf(integration.resultingArtifacts().values()),
                    Set.of(evidence.id()), clock.instant());
            submit(verifier, new VerifyIntegrationCommand(metadata(id, "verify"), proof));
        }

        private FencedTreePublisher.WriteRequest request(Integration integration) throws IOException {
            var revisions = project.view().publishedRevisions();
            var baselines = new HashMap<ArtifactId, ArtifactRevision>();
            var tokens = new HashMap<ArtifactId, Long>();
            for (var reservation : integration.reservations()) {
                var id = reservation.artifactId();
                tokens.put(id, reservation.fencingToken());
                if (reservation.expectedBaseVersion().isPresent()) {
                    var prior = revisions.get(id);
                    if (prior == null) throw new IOException("Reserved baseline was not recorded");
                    baselines.put(id, prior);
                }
            }
            return new FencedTreePublisher.WriteRequest(integration.id(), writer, tokens, baselines);
        }

        private StagedBuild stagedProof(IntegrationProposal proposal, KernelSnapshot snapshot) throws IOException {
            var build = readEvidence(proposal.id(), proposal.supportingEvidence(), snapshot, STAGED, proposal.changes(), StagedBuild.class);
            var result = build.build().result();
            // Three standalone publications carry no passing build by design: a derived-test restoration (the tests it
            // restores are what fails to compile), an import (the operator's keep decides it), and a checkpoint restore
            // (T4-KO: it puts back files this journal published before, checked against that revision under the lock).
            boolean unbuiltByDesign = proposal.standaloneRepair()
                    && (build.gate().equals("derived-test-restoration") && result == BuildResult.COMPILE_ERROR
                    || (build.gate().equals(IMPORT_GATE) || build.gate().equals(RESTORE_GATE))
                    && result == BuildResult.SKIPPED);
            if (!build.changes().equals(proposal.changes()) || !(result == BuildResult.COMPILE_OK || unbuiltByDesign)) {
                throw new IOException("The staged gate did not approve these changes");
            }
            return build;
        }

        private <T> T readEvidence(IntegrationId id, Set<EvidenceId> ids, KernelSnapshot snapshot, EvidenceType type,
                                   ArtifactChangeSet changes, Class<T> target) throws IOException {
            var evidence = snapshot.evidence().get(evidenceId(id, type));
            if (evidence == null || !ids.contains(evidence.id()) || !type.equals(evidence.type())
                    || !verifier.equals(evidence.producer()) || !new EvidenceSubject.IntegrationSubject(id).equals(evidence.subject())
                    || !versions(changes).equals(evidence.evaluatedVersions())) {
                throw new IOException("Integration evidence does not cover the reserved versions");
            }
            try (var record = content.retrieve(evidence.payload())) {
                var bytes = record.readAllBytes();
                if (!HashingUtils.hashBytesSha256(bytes).equals(evidence.payload().digest().value())) {
                    throw new IOException("Integration evidence differs from its stored digest");
                }
                return json.readValue(bytes, target);
            }
        }

        private Evidence evidence(IntegrationId id, EvidenceType type, ArtifactChangeSet changes, Object proof) throws IOException {
            return new Evidence(evidenceId(id, type), type, new EvidenceSubject.IntegrationSubject(id), versions(changes), verifier,
                    Optional.empty(), content.store(new ByteArrayInputStream(json.writeValueAsBytes(proof)), "application/json"),
                    clock.instant());
        }

        private void appendEvidence(Evidence evidence) throws IOException {
            var state = kernel.snapshot();
            if (state.containsEvidence(evidence.id())) return;
            ActorId bootstrap = journal.readAfter(0, 1).getFirst().actor();
            List<DomainEvent> payloads = new ArrayList<>();
            for (var entry : Map.of(writer, EXECUTE, verifier, VERIFY).entrySet()) {
                var actor = entry.getKey();
                var permission = entry.getValue();
                if (state.actors().containsKey(actor)) continue;
                payloads.add(new ActorRegistered(new Actor(actor, permission.operation(), ActorType.SERVICE, Set.of(), true)));
                payloads.add(new AuthorityGranted(new AuthorityGrant(new GrantId(scopedId(projectId, "grant", permission.operation())),
                        actor, bootstrap, permission, new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX)));
            }
            payloads.add(new EvidenceRecorded(evidence));
            var command = scopedId(evidence.id().value(), "command", "record-publication-evidence");
            var events = new ArrayList<EventEnvelope>();
            long revision = state.revision();
            for (var event : payloads) {
                events.add(EventEnvelope.current(EventId.random(), command, projectId, Optional.empty(),
                        ++revision, bootstrap, clock.instant(), event));
            }
            if (journal.appendAtomically(command, state.revision(), events) instanceof CommitResult.Conflict) {
                throw new IOException("Project journal advanced while recording publication evidence");
            }
        }

        private CommandMetadata metadata(IntegrationId id, String action) {
            return new CommandMetadata(scopedId(id.value(), "command", action), projectId, null, kernel.snapshot().revision(), clock.instant());
        }

        private void submit(ActorId actor, KernelCommand command) throws IOException {
            if (kernel.submit(command, new AuthorityContext(actor, clock.instant(), "artifact-publication"))
                    instanceof SubmissionResult.Denied denied) {
                throw new IOException("Kernel refused " + command.getClass().getSimpleName() + ": " + denied.rejection().violations());
            }
        }

        private void requireInputs(Map<String, String> expected) throws IOException {
            if (!expected.equals(CompileProbeWorkspace.inputDigests(output, roles))) {
                throw new IOException("The live artifact tree differs from the verified input manifest");
            }
        }
    }

    private static Map<ArtifactId, ArtifactVersion> versions(ArtifactChangeSet changes) {
        var versions = new HashMap<ArtifactId, ArtifactVersion>();
        for (var change : changes.changes()) {
            versions.put(change.artifactId(), switch (change) {
                case ArtifactCreation creation -> creation.candidate().reference().version();
                case ArtifactModification modification -> modification.candidate().reference().version();
                case ArtifactDeletion deletion -> deletion.base().version();
            });
        }
        return versions;
    }

    private static EvidenceId evidenceId(IntegrationId integration, EvidenceType type) {
        return new EvidenceId(scopedId(integration.value(), "evidence", type.name()));
    }

    private static boolean pending(Integration integration) {
        return switch (integration.status()) {
            case IN_PROGRESS, RECOVERY_REQUIRED, APPLIED -> true;
            default -> false;
        };
    }

    @FunctionalInterface
    private interface Check {
        void verify() throws IOException;
    }

    private static List<Violation> check(RejectionCode code, Check check) {
        try {
            check.verify();
            return List.of();
        } catch (IOException | RuntimeException e) {
            return List.of(new Violation(code, e.toString(), Map.of()));
        }
    }
}
