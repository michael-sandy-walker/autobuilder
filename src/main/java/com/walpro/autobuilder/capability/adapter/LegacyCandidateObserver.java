package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/**
 * Reads and keeps the records of candidates: it re-inspects a proposal before the probe stages it and records the
 * repaired tree the probe's fixes made. Evolution's own candidates are journal proposals (T4-ME), never observed here.
 */
@Slf4j
@Component
@ConditionalOnExpression("${autobuilder.kernel.shadow-enabled:false} or ${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
public class LegacyCandidateObserver {
    private static final String STORAGE_PATH = "meta/kernel-shadow";

    private final FileService files;
    private final RunIdentityService identity;
    private final com.fasterxml.jackson.databind.ObjectMapper json = KernelPersistenceJson.createMapper();

    @Autowired(required = false)
    private LegacyJournalPublication journalPublication;

    @Autowired(required = false)
    private LegacyProjectKernel projectKernel;

    @Autowired
    public LegacyCandidateObserver(FileService files, RunIdentityService identity) {
        this.files = files;
        this.identity = identity;
    }

    public LegacyCandidateObserver(FileService files) {
        this(files, LegacyKernelIdentity.identityOf(files));
    }

    /** The project identity every shadow and journal record of this project carries. */
    UUID projectId() {
        return LegacyKernelIdentity.projectId(identity);
    }

    Optional<Observation> inspect(CycleContextData context, UUID id, Instant createdAt) throws IOException {
        String goal = context.currentSubGoalId() != null ? context.currentSubGoalId() : context.currentGoalId();
        if (context.evolutionOutcome() == null || context.cycleName() == null
                || context.lastAttemptId() == null || goal == null) {
            return Optional.empty();
        }
        var root = files.getRootDir().toRealPath();
        var output = files.resolveSecurePath(context.outputPath()).toRealPath();
        var staging = files.resolveSecurePath("mutations/" + context.cycleName()).toRealPath();
        if (!output.startsWith(root) || !staging.startsWith(root)) {
            throw new IOException("Candidate trees must be inside the project");
        }
        var directory = storageDirectory();
        var project = projectId();
        var actor = scopedProposalAuthor(id).orElseGet(() -> evolutionObserver(project));
        var capture = new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));

        var candidate = new LinkedHashMap<String, byte[]>();
        for (var write : context.evolutionOutcome().addedOrChangedFiles()) {
            candidate.put(write.path(), write.content().getBytes(UTF_8));
        }
        var paths = new TreeSet<>(candidate.keySet());
        for (var deletion : context.evolutionOutcome().deletedFiles()) {
            paths.add(deletion);
            candidate.remove(deletion);
        }

        if (journalPublication != null) {
            journalPublication.reconcile(this, project, output, paths, legacyWriter(project));
        }
        var current = publishedRevisions(project);
        var baseRevisions = new HashMap<String, ArtifactRevision>();
        for (String path : paths) {
            var idOfFile = capture.artifactId(project, path);
            var contents = readFile(output, path);
            if (contents.isPresent()) {
                var captured = capture.captureBaseline(project, path, contents.get(), actor, createdAt);
                baseRevisions.put(path, usePublishedRevision(current, captured, path));
            } else if (current.containsKey(idOfFile)) {
                throw new IOException("Published file is missing at " + path);
            }
            if (candidate.containsKey(path)
                    && readFile(staging, path).filter(bytes -> Arrays.equals(bytes, candidate.get(path))).isEmpty()) {
                throw new IOException("Staged content differs from the proposed write at " + path);
            }
        }

        return capture.capture(project, baseRevisions, candidate, actor, createdAt)
                .map(changes -> new Observation(
                        id, project, goal, context.lastAttemptId(), createdAt, baseRevisions, changes, null
                ));
    }

    Optional<Observation> observeReprobe(
            Observation original, CycleContextData context, MergeRollbackPoint rollback
    ) throws IOException {
        // The repaired tree is its own proposal, written by the repair, never by the original's author.
        var diff = context.projectDiff();
        if (diff == null || diff.changedFiles() == null || diff.deletedPaths() == null || rollback == null) {
            return Optional.empty();
        }
        var paths = new TreeSet<>(diff.changedFiles().keySet());
        paths.addAll(diff.deletedPaths());
        if (!rollback.originalContents().keySet().containsAll(paths)) {
            return Optional.empty();
        }
        var output = files.resolveSecurePath(context.outputPath()).toRealPath();
        if (!output.startsWith(files.getRootDir().toRealPath())) {
            return Optional.empty();
        }
        // T4-MG: the probe may rewrite a path byte for byte as it was (an evolution re-emitting an unchanged file); that
        // is no change. Any other path it wrote outside the diff is one the diff does not show, so nothing is matched.
        for (var written : rollback.originalContents().entrySet()) {
            if (paths.contains(written.getKey())) continue;
            var actual = readFile(output, written.getKey());
            boolean unchanged = rollback.newlyAddedPaths().contains(written.getKey()) ? actual.isEmpty()
                    : actual.isPresent() && Arrays.equals(actual.get(), written.getValue().getBytes(UTF_8));
            if (!unchanged) return Optional.empty();
        }

        var directory = storageDirectory();
        var store = new FileContentStore(directory.resolve("content"));
        var capture = new CandidateManifestCapture(store);
        var project = original.project();
        var actor = LegacyKernelIdentity.repairAuthor(project);
        var at = Instant.now();
        var current = publishedRevisions(project);
        var base = new HashMap<String, ArtifactRevision>();
        var staged = new HashMap<String, byte[]>();
        for (String path : paths) {
            capture.artifactId(project, path);
            if (!rollback.newlyAddedPaths().contains(path)) {
                byte[] originalBytes = rollback.originalContents().get(path).getBytes(UTF_8);
                var captured = capture.captureBaseline(project, path, originalBytes, actor, at);
                var revision = usePublishedRevision(current, captured, path);
                var prior = original.baseRevisions().get(path);
                if (prior != null && !prior.reference().equals(revision.reference())) {
                    return Optional.empty();
                }
                base.put(path, revision);
            } else if (original.baseRevisions().containsKey(path) || current.containsKey(capture.artifactId(project, path))) {
                return Optional.empty();
            }
            var actual = readFile(output, path);
            if (diff.deletedPaths().contains(path)) {
                if (actual.isPresent() || diff.changedFiles().containsKey(path)) {
                    return Optional.empty();
                }
                continue;
            }
            if (actual.isEmpty() || !Arrays.equals(actual.get(), diff.changedFiles().get(path).getBytes(UTF_8))) {
                return Optional.empty();
            }
            staged.put(path, actual.get());
        }
        var changes = capture.capture(project, base, staged, actor, at);
        if (changes.isEmpty()) {
            return Optional.empty();
        }
        var derived = new Observation(UUID.randomUUID(), project, original.legacyGoal(), original.legacyAttempt(),
                at, base, changes.get(), original.id());
        writeObservation(directory.resolve(derived.id() + ".json"), derived);
        return Optional.of(derived);
    }

    private Optional<ActorId> scopedProposalAuthor(UUID id) throws IOException {
        if (projectKernel == null || projectKernel.journal().readAfter(0, 1).isEmpty()) return Optional.empty();
        var state = projectKernel.view().state();
        var mutation = state.mutations().get(new com.walpro.autobuilder.kernel.domain.mutation.MutationId(id));
        if (mutation == null) return Optional.empty();
        var attempt = state.attempts().get(mutation.proposal().attemptId());
        return attempt != null && state.capabilities().containsKey(attempt.capability())
                ? Optional.of(attempt.executor()) : Optional.empty();
    }

    private Map<ArtifactId, ArtifactRevision> publishedRevisions(UUID project)
            throws IOException {
        if (projectKernel != null) return projectKernel.view().of(project).publishedRevisions();
        return journalPublication == null ? Map.of() : journalPublication.currentRevisions(project);
    }

    private ArtifactRevision usePublishedRevision(
            Map<ArtifactId, ArtifactRevision> current,
            ArtifactRevision captured, String path) throws IOException {
        if (projectKernel == null && journalPublication == null) return captured;
        var published = current.get(captured.reference().id());
        if (published == null || !published.content().equals(captured.content())) {
            throw new IOException("Published file differs from its journal revision at " + path);
        }
        return published;
    }

    /** The actor recorded for live changes made by legacy writers outside a staged merge. */
    ActorId legacyWriter(UUID project) {
        return new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-writer").getBytes(UTF_8)));
    }

    private ActorId evolutionObserver(UUID project) {
        return new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-evolution").getBytes(UTF_8)));
    }

    public Optional<Observation> load(UUID id) throws IOException {
        try {
            return Optional.of(json.readValue(Files.readAllBytes(storageDirectory().resolve(id + ".json")), Observation.class));
        } catch (NoSuchFileException ignored) {
            return Optional.empty();
        }
    }

    Optional<byte[]> readFile(Path tree, String path) throws IOException {
        try {
            var real = tree.resolve(path).toRealPath();
            if (!real.startsWith(tree) || !Files.readAttributes(real, BasicFileAttributes.class).isRegularFile()) {
                throw new IOException("Not a project file: " + path);
            }
            return Optional.of(Files.readAllBytes(real));
        } catch (NoSuchFileException ignored) {
            return Optional.empty();
        }
    }

    Path storageDirectory() throws IOException {
        var directory = files.resolveSecurePath(STORAGE_PATH);
        var current = files.getRootDir().toRealPath();
        for (var segment : files.getRootDir().relativize(directory)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in kernel observation storage");
            }
        }
        if (Files.isSymbolicLink(current.resolve("content"))) {
            throw new IOException("Symbolic link in kernel content storage");
        }
        return directory;
    }

    void writeObservation(Path destination, Object observation) throws IOException {
        var directory = destination.getParent();
        Files.createDirectories(directory);
        var temp = Files.createTempFile(directory, "shadow-", ".tmp");
        try {
            json.writeValue(temp.toFile(), observation);
            Files.move(temp, destination, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public record Observation(
            UUID id, UUID project, String legacyGoal, String legacyAttempt, Instant capturedAt,
            Map<String, ArtifactRevision> baseRevisions, ArtifactChangeSet changes, UUID priorCandidateId
    ) {
        public Observation {
            baseRevisions = Map.copyOf(baseRevisions);
        }
    }
}
