package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.build.CompileProbeWorkspace;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;

/** The selected project's journal: opens it (bootstrapping or importing an older project once) and replays it. */
@Component
public class ProjectKernel {
    private final FileService files;
    private final RunIdentityService identity;
    private final ProjectKernelStorage storage;
    private final LegacyProjectImport importer;
    private final FileRoleClassifier roles;

    public ProjectKernel(FileService files, FileRoleClassifier roles, RunIdentityService identity,
                               ProjectKernelStorage storage) {
        this.files = files;
        this.identity = identity;
        this.storage = storage;
        this.roles = roles;
        this.importer = new LegacyProjectImport(files, roles);
    }

    public KernelSnapshot open(String legacyRootGoalId, String specification) throws IOException {
        return open(legacyRootGoalId, specification, null);
    }

    public KernelSnapshot open(String legacyRootGoalId, String specification, List<? extends GoalView> legacyGoals)
            throws IOException {
        var journal = journal();
        var project = KernelIdentity.projectId(identity);
        if (journal.readAfter(0, 1).isEmpty()) {
            var command = scopedId(project, "command", "bootstrap-project");
            var goalId = new GoalId(scopedId(project, "goal", legacyRootGoalId));
            var goal = new Goal(goalId, Optional.empty(),
                    new GoalSpecification("Root goal", specification, Set.of(), List.of()),
                    List.of(), List.of(), GoalStatus.ACTIVE);
            var payload = new ProjectBootstrapped(project, legacyRootGoalId, goal);
            journal.appendAtomically(command, 0, List.of(EventEnvelope.current(
                    new EventId(scopedId(project, "event", "project-bootstrapped")), command, project,
                    Optional.empty(), 1,
                    new ActorId(scopedId(project, "actor", "legacy-project-bootstrap")), Instant.now(), payload)));
        }
        var first = journal.readAfter(0, 1).getFirst();
        if (!(first.payload() instanceof ProjectBootstrapped bootstrap) || !project.equals(bootstrap.projectId())) {
            throw new IOException("Kernel journal does not belong to this project");
        }
        var state = new ReplayingStateRepository(KernelSnapshot.empty(), journal, new KernelEventReducer());
        var command = scopedId(project, "command", "import-legacy-state");
        if (legacyGoals != null && journal.findCommand(command).isEmpty()) {
            var revision = state.load().revision();
            var at = Instant.now();
            var imported = importer.capture(project, contentStore(), legacyGoals, at);
            journal.appendAtomically(command, revision, List.of(EventEnvelope.current(
                    new EventId(scopedId(project, "event", "legacy-state-imported")), command, project,
                    Optional.empty(), revision + 1, first.actor(), at, imported)));
            if (journal.findCommand(command).isEmpty()) {
                throw new IOException("Project journal changed while importing legacy state");
            }
        }
        return state.load();
    }

    private byte[] viewDigest;
    private JournalView view;

    /**
     * The journal replayed once for the adapters. The replay is kept while the journal's bytes stay the same, so a
     * cycle's several readers parse and reduce it once; any append changes the bytes and the next read replays.
     */
    /** T4-ML: the revision the project journal has committed -- what a readout names as the state it shows. */
    public long committedRevision() throws IOException {
        return view().state().revision();
    }

    synchronized JournalView view() throws IOException {
        var journal = journal();
        var bytes = journal.readBytes();
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM does not support SHA-256", e);
        }
        if (view == null || !Arrays.equals(digest, viewDigest)) {
            view = JournalView.replay(journal.parse(bytes));
            viewDigest = digest;
        }
        return view.of(projectId());
    }

    /** The project's files, through which its own records are kept. */
    FileService files() {
        return files;
    }

    UUID projectId() {
        return KernelIdentity.projectId(identity);
    }

    Map<String, String> checkPublishedInputs(JournalView view) throws IOException {
        var known = new HashMap<String, String>();
        var revisions = view.publishedRevisions();
        for (var artifact : view.state().artifacts().values()) {
            var revision = revisions.get(artifact.id());
            if (revision == null) throw new IOException("Missing published revision for " + artifact.name());
            known.put(artifact.name(), revision.content().digest().value());
        }
        CompileProbeWorkspace.validatePath(files.getRootDir().toString(), "output");
        var actual = CompileProbeWorkspace.inputDigests(files.resolveSecurePath("output"), roles);
        if (!known.equals(actual)) throw new IOException("Published goal evidence does not match the journal's live tree");
        return actual;
    }

    /**
     * T4-KO: the journal replayed up to and including {@code revision}. Fails when the journal never committed that
     * revision, or belongs to another project.
     */
    JournalView viewAt(long revision) throws IOException {
        var journal = journal();
        var prefix = journal.parse(journal.readBytes()).stream().filter(e -> e.sequence() <= revision).toList();
        if (prefix.isEmpty() || prefix.getLast().sequence() != revision) {
            throw new IOException("the project journal has no committed revision " + revision);
        }
        return JournalView.replay(prefix).of(projectId());
    }

    /** T4-KO: the project's published files at {@code revision}, by path -> content digest. */
    Map<String, String> publishedDigestsAt(long revision) throws IOException {
        var view = viewAt(revision);
        var digests = new java.util.TreeMap<String, String>();
        for (var entry : view.publishedRevisions().entrySet()) {
            var artifact = view.state().artifacts().get(entry.getKey());
            if (artifact == null) throw new IOException("the journal names no file for published revision " + entry.getKey());
            digests.put(artifact.name(), entry.getValue().content().digest().value());
        }
        return digests;
    }

    Map<String, String> publishedFileContents(JournalView view) throws IOException {
        var files = new HashMap<String, String>();
        var store = contentStore();
        for (var revision : view.publishedRevisions().values()) {
            var content = revision.content();
            try (var input = store.retrieve(content)) {
                var bytes = input.readAllBytes();
                if (!com.walpro.autobuilder.util.HashingUtils.hashBytesSha256(bytes).equals(content.digest().value())) {
                    throw new IOException("Corrupt published content for " + revision.reference().id());
                }
                var artifact = view.state().artifacts().get(revision.reference().id());
                files.put(artifact.name(), new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return Map.copyOf(files);
    }

    FileEventJournal journal() throws IOException {
        return storage.journal();
    }

    ArtifactStore contentStore() throws IOException {
        return storage.contentStore();
    }

}
