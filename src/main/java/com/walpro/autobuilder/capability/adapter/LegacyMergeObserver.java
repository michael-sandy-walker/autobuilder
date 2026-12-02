package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Observes the combined merge result and its disposition at the legacy write boundary. */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.shadow-enabled", havingValue = "true")
public class LegacyMergeObserver {
    private final FileService files;
    private final LegacyCandidateObserver observations;

    public LegacyMergeObserver(FileService files, LegacyCandidateObserver observations) {
        this.files = files;
        this.observations = observations;
    }

    /**
     * Records the immediate pre-merge baseline and the bytes staged for the gate.
     * The baseline can already include writes staged by evaluation.
     */
    public Optional<Staged> staged(
            CycleContextData context, Map<String, String> original, Set<String> newlyAdded,
            Collection<String> written, Set<String> deleted, Set<String> contributingCycles
    ) {
        if (written.isEmpty() && deleted.isEmpty()) {
            return Optional.empty();
        }
        try {
            var directory = observations.storageDirectory();
            var root = files.getRootDir().toRealPath();
            var project = UUID.nameUUIDFromBytes(root.toString().getBytes(UTF_8));
            var actor = new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-merge").getBytes(UTF_8)));
            var capture = capture(directory);
            var at = Instant.now();
            var paths = new HashSet<>(written);
            paths.addAll(deleted);
            var base = new HashMap<String, ArtifactRevision>();
            for (String path : paths) {
                if (!newlyAdded.contains(path)) {
                    base.put(path, capture.captureBaseline(project, path, original.get(path).getBytes(UTF_8), actor, at));
                }
            }
            var contributors = new HashSet<>(contributingCycles);
            if (context.evolutionOutcome() != null && context.evolutionOutcome().deletedFiles() != null
                    && context.evolutionOutcome().deletedFiles().stream().anyMatch(deleted::contains)) {
                contributors.add(context.cycleName());
            }
            var staged = new Staged(UUID.randomUUID(), project, actor, context.cycleName(), contributors, paths,
                    base, changes(context, project, actor, paths, base, capture, at), at);
            observations.writeObservation(directory.resolve("merge-staged-" + staged.id() + ".json"), staged);
            return Optional.of(staged);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture staged merge for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    public void completed(CycleContextData context, Staged staged, BuildOutcome build, boolean rolledBack) {
        try {
            var directory = observations.storageDirectory();
            var at = Instant.now();
            var remaining = changes(context, staged.project(), staged.observer(), staged.paths(),
                    staged.baseRevisions(), capture(directory), at);
            var outcome = new Outcome(staged.id(), build, rolledBack, remaining, at);
            observations.writeObservation(directory.resolve("merge-outcome-" + staged.id() + ".json"), outcome);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture merge outcome for cycle {}: {}", context.cycleName(), e.toString());
        }
    }

    private CandidateManifestCapture capture(Path directory) {
        return new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));
    }

    private Optional<ArtifactChangeSet> changes(
            CycleContextData context, UUID project, ActorId actor, Set<String> paths,
            Map<String, ArtifactRevision> base, CandidateManifestCapture capture, Instant at
    ) throws IOException {
        var tree = files.resolveSecurePath(context.outputPath()).toRealPath();
        if (!tree.startsWith(files.getRootDir().toRealPath())) {
            throw new IOException("Merge tree must be inside the project");
        }
        Map<String, byte[]> current = new HashMap<>();
        for (String path : paths) {
            capture.artifactId(project, path);
            observations.readFile(tree, path).ifPresent(bytes -> current.put(path, bytes));
        }
        return capture.capture(project, base, current, actor, at);
    }

    public record Staged(
            UUID id, UUID project, ActorId observer, String cycle, Set<String> contributingCycles,
            Set<String> paths, Map<String, ArtifactRevision> baseRevisions,
            Optional<ArtifactChangeSet> synthesizedChanges, Instant stagedAt
    ) {
        public Staged {
            contributingCycles = Set.copyOf(contributingCycles);
            paths = Set.copyOf(paths);
            baseRevisions = Map.copyOf(baseRevisions);
        }
    }

    public record Outcome(
            UUID stagedId, BuildOutcome build, boolean rollbackReported,
            Optional<ArtifactChangeSet> remainingChanges, Instant observedAt
    ) {}
}
