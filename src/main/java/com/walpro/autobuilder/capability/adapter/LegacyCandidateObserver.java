package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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

/** Captures the initial candidate without making any execution or publication decision. */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.shadow-enabled", havingValue = "true")
public class LegacyCandidateObserver {
    private static final String STORAGE_PATH = "meta/kernel-shadow";

    private final FileService files;
    private final com.fasterxml.jackson.databind.ObjectMapper json = KernelPersistenceJson.createMapper();

    public LegacyCandidateObserver(FileService files) {
        this.files = files;
    }

    public Optional<UUID> observe(CycleContextData context) {
        String goal = context.currentSubGoalId() != null ? context.currentSubGoalId() : context.currentGoalId();
        if (context.evolutionOutcome() == null || context.cycleName() == null
                || context.lastAttemptId() == null || goal == null) {
            return Optional.empty();
        }
        try {
            var root = files.getRootDir().toRealPath();
            var output = files.resolveSecurePath(context.outputPath()).toRealPath();
            var staging = files.resolveSecurePath("mutations/" + context.cycleName()).toRealPath();
            if (!output.startsWith(root) || !staging.startsWith(root)) {
                throw new IOException("Candidate trees must be inside the project");
            }
            var directory = files.resolveSecurePath(STORAGE_PATH);
            // Reject symlinked storage before it can create files outside the project.
            verifyStoragePath(root, directory);
            var project = UUID.nameUUIDFromBytes(root.toString().getBytes(UTF_8));
            var actor = new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-evolution").getBytes(UTF_8)));
            var capture = new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));
            var createdAt = Instant.now();

            var candidate = new LinkedHashMap<String, byte[]>();
            for (var write : context.evolutionOutcome().addedOrChangedFiles()) {
                candidate.put(write.path(), write.content().getBytes(UTF_8));
            }
            var paths = new TreeSet<>(candidate.keySet());
            for (var deletion : context.evolutionOutcome().deletedFiles()) {
                paths.add(deletion);
                candidate.remove(deletion);
            }

            var baseRevisions = new HashMap<String, ArtifactRevision>();
            for (String path : paths) {
                capture.artifactId(project, path); // Validate before reading either tree.
                readFile(output, path).ifPresent(bytes -> baseRevisions.put(
                        path, capture.captureBaseline(project, path, bytes, actor, createdAt)
                ));
                if (candidate.containsKey(path)
                        && readFile(staging, path).filter(bytes -> Arrays.equals(bytes, candidate.get(path))).isEmpty()) {
                    throw new IOException("Staged content differs from the proposed write at " + path);
                }
            }

            var changes = capture.capture(project, baseRevisions, candidate, actor, createdAt);
            if (changes.isEmpty()) {
                return Optional.empty();
            }

            var id = UUID.randomUUID();
            writeObservation(directory, new Observation(
                    id, project, goal, context.lastAttemptId(), createdAt, baseRevisions, changes.get()
            ));
            return Optional.of(id);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture kernel candidate for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    public Optional<Observation> load(UUID id) throws IOException {
        var directory = files.resolveSecurePath(STORAGE_PATH);
        verifyStoragePath(files.getRootDir().toRealPath(), directory);
        try {
            return Optional.of(json.readValue(Files.readAllBytes(directory.resolve(id + ".json")), Observation.class));
        } catch (NoSuchFileException ignored) {
            return Optional.empty();
        }
    }

    private Optional<byte[]> readFile(Path tree, String path) throws IOException {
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

    private void verifyStoragePath(Path root, Path directory) throws IOException {
        var current = root;
        for (var segment : files.getRootDir().relativize(directory)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in kernel observation storage");
            }
        }
        if (Files.isSymbolicLink(current.resolve("content"))) {
            throw new IOException("Symbolic link in kernel content storage");
        }
    }

    private void writeObservation(Path directory, Observation observation) throws IOException {
        Files.createDirectories(directory);
        var temp = Files.createTempFile(directory, "candidate-", ".tmp");
        try {
            json.writeValue(temp.toFile(), observation);
            Files.move(temp, directory.resolve(observation.id() + ".json"), ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public record Observation(
            UUID id, UUID project, String legacyGoal, String legacyAttempt, Instant capturedAt,
            Map<String, ArtifactRevision> baseRevisions, ArtifactChangeSet changes
    ) {
        public Observation {
            baseRevisions = Map.copyOf(baseRevisions);
        }
    }
}
