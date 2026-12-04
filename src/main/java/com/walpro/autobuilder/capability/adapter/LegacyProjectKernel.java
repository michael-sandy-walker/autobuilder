package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.BuildToolProbeProperties;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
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

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;

/** Opens the journal used by a live legacy project during kernel migration. */
@Component
@ConditionalOnExpression("${autobuilder.kernel.project-journal-enabled:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
public class LegacyProjectKernel {
    static final String JOURNAL_PATH = "meta/kernel/project-events.json";
    private final FileService files;
    private final RunIdentityService identity;
    private final LegacyProjectImport importer;
    private final FileRoleClassifier roles;

    @Autowired
    public LegacyProjectKernel(FileService files, FileRoleClassifier roles, RunIdentityService identity) {
        this.files = files;
        this.identity = identity;
        this.roles = roles;
        this.importer = new LegacyProjectImport(files, roles);
    }

    LegacyProjectKernel(FileService files) {
        this(files, new FileRoleClassifier(new BuildToolProbeProperties()),
                LegacyKernelIdentity.identityOf(files));
    }

    public KernelSnapshot open(String legacyRootGoalId, String specification) throws IOException {
        return open(legacyRootGoalId, specification, null);
    }

    public KernelSnapshot open(String legacyRootGoalId, String specification, List<GoalEntity> legacyGoals)
            throws IOException {
        var root = files.getRootDir().toRealPath();
        var project = LegacyKernelIdentity.projectId(identity);
        var journal = journal();
        var path = root.resolve(JOURNAL_PATH);
        if (journal.readAfter(0, 1).isEmpty()) {
            var command = scopedId(project, "command", "bootstrap-project");
            var goalId = new GoalId(scopedId(project, "goal", legacyRootGoalId));
            var goal = new Goal(goalId, Optional.empty(),
                    new GoalSpecification("Root goal", specification, Set.of(), List.of()),
                    List.of(), List.of(), GoalStatus.ACTIVE);
            var payload = new ProjectBootstrapped(project, legacyRootGoalId, goal);
            journal.appendAtomically(command, 0, List.of(new EventEnvelope(
                    new EventId(scopedId(project, "event", "project-bootstrapped")), command, project,
                    Optional.empty(), 1, 1, "ProjectBootstrapped",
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
            var imported = importer.capture(project, path.getParent(), legacyGoals, at);
            journal.appendAtomically(command, revision, List.of(new EventEnvelope(
                    new EventId(scopedId(project, "event", "legacy-state-imported")), command, project,
                    Optional.empty(), revision + 1, 1, "LegacyStateImported", first.actor(), at, imported)));
            if (journal.findCommand(command).isEmpty()) {
                throw new IOException("Project journal changed while importing legacy state");
            }
        }
        return state.load();
    }

    private byte[] viewDigest;
    private LegacyJournalView view;

    /**
     * The journal replayed once for the adapters. The replay is kept while the journal's bytes stay the same, so a
     * cycle's several readers parse and reduce it once; any append changes the bytes and the next read replays.
     */
    synchronized LegacyJournalView view() throws IOException {
        var journal = journal();
        var bytes = journal.readBytes();
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM does not support SHA-256", e);
        }
        if (view == null || !Arrays.equals(digest, viewDigest)) {
            view = LegacyJournalView.replay(journal.parse(bytes));
            viewDigest = digest;
        }
        return view.of(projectId());
    }

    UUID projectId() {
        return LegacyKernelIdentity.projectId(identity);
    }

    Map<String, String> checkPublishedInputs(LegacyJournalView view) throws IOException {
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

    Map<String, String> publishedFileContents(LegacyJournalView view) throws IOException {
        var files = new HashMap<String, String>();
        var store = contentStore();
        for (var revision : view.publishedRevisions().values()) {
            var content = revision.content();
            try (var input = store.retrieve(content.id())) {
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
        var root = files.getRootDir().toRealPath();
        var path = root;
        for (String segment : JOURNAL_PATH.split("/")) {
            path = path.resolve(segment);
            if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in project journal path: " + path);
        }
        if (Files.isSymbolicLink(path.resolveSibling(path.getFileName() + ".lock"))) {
            throw new IOException("Symbolic link in project journal lock path");
        }
        return new FileEventJournal(path);
    }

    FileContentStore contentStore() throws IOException {
        var location = files.getRootDir().toRealPath().resolve(JOURNAL_PATH).getParent().resolve("content");
        if (Files.isSymbolicLink(location)) throw new IOException("Symbolic link in kernel content path");
        return new FileContentStore(location);
    }

}
