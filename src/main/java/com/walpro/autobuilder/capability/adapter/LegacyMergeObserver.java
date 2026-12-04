package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.util.HashingUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Observes the combined merge result and its disposition at the legacy write boundary. */
@Slf4j
@Component
@ConditionalOnExpression("${autobuilder.kernel.shadow-enabled:false} or ${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
public class LegacyMergeObserver {
    private final FileService files;
    private final LegacyCandidateObserver observations;

    @Autowired(required = false)
    private LegacyJournalContributors journalContributors;

    @Autowired(required = false)
    private LegacyJournalPublication journalPublication;

    public LegacyMergeObserver(FileService files, LegacyCandidateObserver observations) {
        this.files = files;
        this.observations = observations;
    }

    /** Stores the exact variants consumed by synthesis and the digests of the two complete input trees. */
    public ManifestCapture recordManifest(Staged staged, Map<String, String> baseline, Map<String, String> candidate,
                               Map<String, Map<String, String>> variants, Map<String, Set<String>> deletions)
            throws IOException {
        var directory = observations.storageDirectory();
        var store = new FileContentStore(directory.resolve("content"));
        Map<String, Contribution> contributions = new TreeMap<>();
        for (var cycle : staged.contributingCycles()) {
            Map<String, ContentReference> writes = new TreeMap<>();
            for (var file : variants.getOrDefault(cycle, Map.of()).entrySet()) {
                try (var bytes = new ByteArrayInputStream(file.getValue().getBytes(UTF_8))) {
                    writes.put(file.getKey(), store.store(bytes, "application/octet-stream"));
                }
            }
            var deleted = deletions.getOrDefault(cycle, Set.of());
            if (writes.isEmpty() && deleted.isEmpty()) throw new IOException("No captured inputs for contributing cycle " + cycle);
            contributions.put(cycle, new Contribution(writes, deleted));
        }
        if (contributions.isEmpty()) throw new IOException("Staged merge has no contributing proposals");
        var manifest = new Manifest(staged.id(), baseline, candidate, contributions);
        observations.writeObservation(directory.resolve("merge-manifest-" + staged.id() + ".json"), manifest);
        return new ManifestCapture(manifest, recordJournalVerdicts(staged, manifest));
    }

    /** Rechecks contributor acceptance before publication and refreshes the recorded journal revision. */
    public boolean recordJournalVerdicts(Staged staged, Manifest manifest) {
        if (journalContributors == null) return false;
        try {
            var witness = journalContributors.match(staged, manifest);
            observations.writeObservation(observations.storageDirectory()
                    .resolve("merge-kernel-contributors-" + staged.id() + ".json"), witness);
            return witness.unmatched().isEmpty() && witness.matched().keySet().equals(staged.contributingCycles());
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to match staged merge {} to committed journal decisions: {}", staged.id(), e.toString());
            return false;
        }
    }

    /** Retires journal-selected candidates whose staged merge failed its build. */
    public void rejectJournalCandidates(String cycle, Set<MutationId> candidates) {
        if (journalContributors == null || candidates.isEmpty()) return;
        try {
            journalContributors.reject(cycle, candidates, observations.legacyWriter(observations.projectId()));
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to record rejected journal candidates of merge {}: {}", cycle, e.toString());
        }
    }

    /** Counts a merge attempt for every journal-selected candidate it left accepted and unpublished. */
    public void deferJournalCandidates(String cycle, Set<MutationId> candidates, String reason) {
        if (journalContributors == null || candidates.isEmpty()) return;
        try {
            journalContributors.defer(cycle, candidates, reason, observations.legacyWriter(observations.projectId()));
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to record deferred journal candidates of merge {}: {}", cycle, e.toString());
        }
    }

    public record ManifestCapture(Manifest manifest, boolean fullyMatched) {}

    /** Records the gate and the exact input tree approved by it before publication begins. */
    public void recordVerifiedInputs(Staged staged, Map<String, String> inputs, BuildOutcome build) throws IOException {
        var directory = observations.storageDirectory();
        var verified = new VerifiedInputs(staged.id(), inputs, build, Instant.now());
        observations.writeObservation(directory.resolve("merge-verified-" + staged.id() + ".json"), verified);
    }

    /** Records the actual live bytes after the verified legacy publisher returns successfully. */
    public void recordPublication(String outputPath, Staged staged, Repaired repaired,
                                  Map<String, String> baseline, Map<String, String> verified) {
        if (journalPublication == null) return;
        var paths = repaired == null ? staged.paths() : repaired.paths();
        try {
            var matchFile = observations.storageDirectory().resolve("merge-kernel-contributors-" + staged.id() + ".json");
            var matched = new HashMap<String, MutationId>();
            if (Files.isRegularFile(matchFile)) {
                var witness = KernelPersistenceJson.createMapper()
                        .readValue(matchFile.toFile(), LegacyJournalContributors.Witness.class);
                witness.matched().forEach((cycle, contribution) -> matched.put(cycle, contribution.mutation()));
            }
            journalPublication.record(observations, outputPath, staged, paths, baseline, verified, matched);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to record published revisions for merge {}: {}", staged.id(), e.toString());
            try {
                // The live write happened: let the journal follow it, leaving the contributors accepted on a stale base.
                journalPublication.reconcile(observations, staged.project(), files.resolveSecurePath(outputPath).toRealPath(),
                        paths, observations.legacyWriter(staged.project()));
            } catch (IOException | RuntimeException again) {
                log.warn("Unable to observe published files of merge {}: {}", staged.id(), again.toString());
            }
        }
    }

    public record Contribution(Map<String, ContentReference> writes, Set<String> deletions) {}

    public record Manifest(UUID stagedId, Map<String, String> baseline, Map<String, String> synthesized,
                           Map<String, Contribution> contributions) {}

    public record VerifiedInputs(UUID stagedId, Map<String, String> inputs, BuildOutcome build, Instant verifiedAt) {}

    public void recordVerifiedTreeRepair(String rule, Map<String, String> baseline, Map<String, String> inputs,
                                         Map<String, String> writes, Set<String> deletions, BuildOutcome build)
            throws IOException {
        var directory = observations.storageDirectory();
        var store = new FileContentStore(directory.resolve("content"));
        Map<String, ContentReference> contents = new TreeMap<>();
        for (var entry : writes.entrySet()) {
            contents.put(entry.getKey(), store.store(new ByteArrayInputStream(entry.getValue().getBytes(UTF_8)),
                    "application/octet-stream"));
        }
        observations.writeObservation(directory.resolve("tree-repair-verified-" + UUID.randomUUID() + ".json"),
                new VerifiedTreeRepair(rule, baseline, inputs, contents, deletions, build, Instant.now()));
    }

    public record VerifiedTreeRepair(String rule, Map<String, String> baseline, Map<String, String> inputs,
                                     Map<String, ContentReference> writes, Set<String> deletions, BuildOutcome build,
                                     Instant verifiedAt) {}

    /** Records a standalone repair and the inputs that passed its package gate before the POM is replaced. */
    public void recordVerifiedBuildRepair(String cycle, String rule, String path, String before, String after,
                                          Map<String, String> baseline, Map<String, String> inputs, String command)
            throws IOException {
        var directory = observations.storageDirectory();
        var id = UUID.randomUUID();
        var store = new FileContentStore(directory.resolve("content"));
        var previous = store.store(new ByteArrayInputStream(before.getBytes(UTF_8)), "application/xml");
        var repaired = store.store(new ByteArrayInputStream(after.getBytes(UTF_8)), "application/xml");
        var witness = new VerifiedBuildRepair(id, cycle, rule, path, previous, repaired, baseline, inputs,
                command, Instant.now());
        observations.writeObservation(directory.resolve("build-repair-verified-" + id + ".json"), witness);
    }

    public record VerifiedBuildRepair(UUID id, String cycle, String rule, String path, ContentReference before,
                                      ContentReference after, Map<String, String> baseline,
                                      Map<String, String> inputs, String packageCommand, Instant verifiedAt) {}

    /**
     * Records the immediate pre-merge baseline and the bytes staged for the gate.
     * The baseline can already include writes staged by evaluation.
     */
    public Optional<Staged> staged(
            CycleContextData context, Map<String, String> original, Set<String> newlyAdded,
            Collection<String> written, Set<String> deleted, Set<String> contributingCycles
    ) {
        return staged(context, original, newlyAdded, written, deleted, contributingCycles, false);
    }

    public Optional<Staged> staged(
            CycleContextData context, Map<String, String> original, Set<String> newlyAdded,
            Collection<String> written, Set<String> deleted, Set<String> contributingCycles, boolean isolated
    ) {
        if (written.isEmpty() && deleted.isEmpty()) {
            return Optional.empty();
        }
        try {
            var directory = observations.storageDirectory();
            var project = observations.projectId();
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
            if (!isolated && context.evolutionOutcome() != null && context.evolutionOutcome().deletedFiles() != null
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

    /** Captures the repair relative to synthesis and the final candidate relative to the live baseline. */
    public Optional<Repaired> repaired(CycleContextData context, Staged staged, Map<String, Optional<String>> before) {
        try {
            var directory = observations.storageDirectory();
            var capture = capture(directory);
            var at = Instant.now();
            var base = new HashMap<>(staged.baseRevisions());
            var synthesized = new HashMap<ArtifactId, ArtifactRevision>();
            staged.synthesizedChanges().ifPresent(set -> {
                for (var change : set.changes()) {
                    switch (change) {
                        case ArtifactCreation creation -> synthesized.put(creation.artifactId(), creation.candidate());
                        case ArtifactModification modification -> synthesized.put(modification.artifactId(), modification.candidate());
                        default -> { }
                    }
                }
            });
            var repairBase = new HashMap<String, ArtifactRevision>();
            for (var entry : before.entrySet()) {
                if (entry.getValue().isEmpty()) continue;
                var path = entry.getKey();
                var content = entry.getValue().get();
                if (!staged.paths().contains(path)) {
                    base.put(path, capture.captureBaseline(staged.project(), path, content.getBytes(UTF_8), staged.observer(), at));
                }
                var revision = synthesized.getOrDefault(capture.artifactId(staged.project(), path), base.get(path));
                if (revision == null || !revision.content().digest().value().equals(HashingUtils.hashSha256(content))) {
                    throw new IOException("Repair input differs from staged synthesis at " + path);
                }
                repairBase.put(path, revision);
            }
            var paths = new HashSet<>(staged.paths());
            paths.addAll(before.keySet());
            var repair = new Repaired(staged.id(), paths, base,
                    changes(context, staged.project(), staged.observer(), before.keySet(), repairBase, capture, at),
                    changes(context, staged.project(), staged.observer(), paths, base, capture, at), at);
            observations.writeObservation(directory.resolve("merge-repaired-" + staged.id() + ".json"), repair);
            return Optional.of(repair);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture repaired merge for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    public void completed(CycleContextData context, Staged staged, BuildOutcome build, boolean rolledBack) {
        completed(context, staged, null, build, rolledBack);
    }

    public void completed(CycleContextData context, Staged staged, Repaired repaired, BuildOutcome build, boolean rolledBack) {
        try {
            var directory = observations.storageDirectory();
            var at = Instant.now();
            var paths = repaired == null ? staged.paths() : repaired.paths();
            var base = repaired == null ? staged.baseRevisions() : repaired.baseRevisions();
            var remaining = changes(context, staged.project(), staged.observer(), paths, base, capture(directory), at);
            var outcome = new Outcome(staged.id(), build, rolledBack, remaining, at);
            observations.writeObservation(directory.resolve("merge-outcome-" + staged.id() + ".json"), outcome);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture merge outcome for cycle {}: {}", context.cycleName(), e.toString());
        }
    }

    public record Repaired(
            UUID stagedId, Set<String> paths, Map<String, ArtifactRevision> baseRevisions,
            Optional<ArtifactChangeSet> repairs, Optional<ArtifactChangeSet> finalChanges, Instant stagedAt
    ) {
        public Repaired {
            paths = Set.copyOf(paths);
            baseRevisions = Map.copyOf(baseRevisions);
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
