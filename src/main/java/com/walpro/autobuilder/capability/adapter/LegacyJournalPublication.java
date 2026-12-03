package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.event.mutation.LegacyLiveChangeObserved;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergePublished;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.util.HashingUtils;
import lombok.extern.slf4j.Slf4j;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Objects;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;

/** Records what the verified legacy merge published until the kernel owns the write. */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.project-journal-enabled", havingValue = "true")
final class LegacyJournalPublication {
    private final FileService files;
    private final LegacyProjectKernel project;

    LegacyJournalPublication(FileService files, LegacyProjectKernel project) {
        this.files = files;
        this.project = project;
    }

    Map<ArtifactId, ArtifactRevision> currentRevisions(UUID projectId) throws IOException {
        return Map.copyOf(readTree(projectId, project.journal().readAfter(0, Integer.MAX_VALUE)).revisions());
    }

    void record(LegacyCandidateObserver observations, String outputPath, LegacyMergeObserver.Staged staged,
                Set<String> paths, Map<String, String> baseline, Map<String, String> verified,
                Map<String, MutationId> matched) throws IOException {
        var journal = project.journal();
        var command = scopedId(staged.id(), "command", "record-legacy-publication");
        if (journal.findCommand(command).isPresent()) return;
        var tree = readTree(staged.project(), journal.readAfter(0, Integer.MAX_VALUE));
        var live = files.resolveSecurePath(outputPath).toRealPath();
        if (!live.startsWith(files.getRootDir().toRealPath())) {
            throw new IOException("Published output is outside the project");
        }
        var capture = new CandidateManifestCapture(project.contentStore());
        Map<String, ArtifactRevision> before = new HashMap<>();
        Map<String, byte[]> after = new HashMap<>();
        for (var path : paths) {
            var revision = tree.revisions().get(capture.artifactId(staged.project(), path));
            if (revision == null ? baseline.containsKey(path)
                    : !revision.content().digest().value().equals(baseline.get(path))) {
                throw new IOException("Journal baseline differs from staged merge at " + path);
            }
            if (revision != null) before.put(path, revision);
            var bytes = observations.readFile(live, path);
            String digest = bytes.isPresent() ? HashingUtils.hashBytesSha256(bytes.get()) : null;
            if (!java.util.Objects.equals(digest, verified.get(path))) {
                throw new IOException("Published input differs from verified merge at " + path);
            }
            bytes.ifPresent(value -> after.put(path, value));
        }
        var at = Instant.now();
        var changes = capture.capture(staged.project(), before, after, staged.observer(), at);
        if (changes.isEmpty()) return;
        append(journal, command, staged.project(), tree.state(), staged.observer(), new LegacyMergePublished(staged.id(), staged.cycle(),
                staged.contributingCycles(), matched, changes.get()));
    }

    /**
     * Records the live bytes of {@code paths} where they differ from the journal's current revisions. Until the
     * kernel owns every write, other legacy writers change {@code output/} without the journal; without this, a
     * file they touched could never be proposed against again.
     */
    void reconcile(LegacyCandidateObserver observations, UUID projectId, Path output, Collection<String> paths,
                   ActorId observer) throws IOException {
        var journal = project.journal();
        var tree = readTree(projectId, journal.readAfter(0, Integer.MAX_VALUE));
        var capture = new CandidateManifestCapture(project.contentStore());
        Map<String, ArtifactRevision> before = new HashMap<>();
        Map<String, byte[]> after = new HashMap<>();
        for (var path : paths) {
            var revision = tree.revisions().get(capture.artifactId(projectId, path));
            var bytes = observations.readFile(output, path);
            var recorded = revision == null ? null : revision.content().digest().value();
            if (Objects.equals(recorded, bytes.map(HashingUtils::hashBytesSha256).orElse(null))) continue;
            if (revision != null) before.put(path, revision);
            bytes.ifPresent(value -> after.put(path, value));
        }
        var changes = capture.capture(projectId, before, after, observer, Instant.now());
        if (changes.isEmpty()) return;
        var command = scopedId(projectId, "command", "observe-live-change:" + tree.state().revision());
        if (journal.findCommand(command).isPresent()) {
            throw new IOException("Journal changed while observing live changes");
        }
        append(journal, command, projectId, tree.state(), observer, new LegacyLiveChangeObserved(changes.get()));
        log.info("Recorded live changes made outside the journal: {}", changes.get().changes().size());
    }

    private void append(FileEventJournal journal, UUID command, UUID projectId, KernelSnapshot state, ActorId actor,
                        com.walpro.autobuilder.kernel.event.DomainEvent payload) throws IOException {
        var event = new EventEnvelope(EventId.random(), command, projectId, Optional.empty(),
                state.revision() + 1, 1, payload.getClass().getSimpleName(), actor, Instant.now(), payload);
        new KernelEventReducer().apply(state, event);
        if (journal.appendAtomically(command, state.revision(), List.of(event)) instanceof CommitResult.Conflict) {
            throw new IOException("Journal changed while recording a legacy live change");
        }
    }

    private Tree readTree(UUID projectId, List<EventEnvelope> events) throws IOException {
        if (events.isEmpty() || !(events.getFirst().payload() instanceof ProjectBootstrapped bootstrap)
                || !bootstrap.projectId().equals(projectId)) {
            throw new IOException("Project journal is missing or belongs to another lineage");
        }
        var revisions = new HashMap<ArtifactId, ArtifactRevision>();
        var reducer = new KernelEventReducer();
        var state = KernelSnapshot.empty();
        boolean imported = false;
        for (var event : events) {
            state = reducer.apply(state, event);
            if (event.payload() instanceof LegacyStateImported initial) {
                imported = true;
                initial.baseline().values().forEach(revision -> revisions.put(revision.reference().id(), revision));
            } else if (event.payload() instanceof LegacyMergePublished published) {
                apply(revisions, published.changes());
            } else if (event.payload() instanceof LegacyLiveChangeObserved observed) {
                apply(revisions, observed.changes());
            }
        }
        if (!imported) throw new IOException("Project journal has no published baseline");
        return new Tree(state, revisions);
    }

    private static void apply(Map<ArtifactId, ArtifactRevision> revisions, ArtifactChangeSet changes) {
        for (var change : changes.changes()) {
            switch (change) {
                case ArtifactCreation creation -> revisions.put(creation.artifactId(), creation.candidate());
                case ArtifactModification modification -> revisions.put(modification.artifactId(), modification.candidate());
                case ArtifactDeletion deletion -> revisions.remove(deletion.artifactId());
            }
        }
    }

    private record Tree(KernelSnapshot state, Map<ArtifactId, ArtifactRevision> revisions) {}
}
