package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;

/** Captures the initial live tree and imports only proposals with an exact historical manifest. */
final class LegacyProjectImport {
    private static final CapabilityReference EVOLUTION = new CapabilityReference(
            new CapabilityId("autobuilder", "legacy-evolution"), new CapabilityVersion("1"));
    private final FileService files;
    private final FileRoleClassifier roles;

    LegacyProjectImport(FileService files, FileRoleClassifier roles) {
        this.files = files;
        this.roles = roles;
    }

    LegacyStateImported capture(UUID project, Path journalDirectory, List<GoalEntity> legacyGoals, Instant at)
            throws IOException {
        var contentPath = journalDirectory.resolve("content");
        if (Files.isSymbolicLink(contentPath)) throw new IOException("Symbolic link in kernel content path");
        var store = new FileContentStore(contentPath);
        var capture = new CandidateManifestCapture(store);
        var authority = new ActorId(scopedId(project, "actor", "legacy-project-bootstrap"));
        var goals = new LinkedHashMap<GoalId, Goal>();
        for (var entry : legacyGoals) {
            var id = goalId(project, entry.getId());
            var parent = Optional.ofNullable(entry.getParentId()).map(value -> goalId(project, value));
            var status = switch (entry.getStatus()) {
                case ACTIVE -> GoalStatus.ACTIVE;
                case COMPLETED -> GoalStatus.FULFILLED;
                case GIVEN_UP -> GoalStatus.FAILED;
                case SUBSUMED -> GoalStatus.CANCELLED;
            };
            goals.put(id, new Goal(id, parent, specification(entry.getDescription()), List.of(), List.of(), status));
        }
        var relationships = goals.values().stream().filter(goal -> goal.parentGoalId().isPresent())
                .map(goal -> new GoalRelationship(goal.parentGoalId().orElseThrow(), goal.id(),
                        goal.status() == GoalStatus.CANCELLED ? GoalRelationshipType.OPTIONAL_SUBGOAL
                                : GoalRelationshipType.REQUIRED_SUBGOAL)).toList();

        var dir = new LegacyCandidateObserver(files).storageDirectory();
        var legacyStore = new FileContentStore(dir.resolve("content"));
        var attempts = new LinkedHashMap<ExecutionAttemptId, ExecutionAttempt>();
        var candidates = new LinkedHashMap<UUID, LegacyCandidateObserver.Observation>();
        var proposals = new ArrayList<MutationProposal>();
        var evidence = new ArrayList<Evidence>();
        if (Files.isDirectory(dir)) {
            var json = KernelPersistenceJson.createMapper();
            List<Path> records;
            try (var entries = Files.list(dir)) {
                records = entries.sorted().toList();
            }
            for (var record : records) {
                if (!record.getFileName().toString().matches("[0-9a-f-]{36}\\.json")) continue;
                requireRegular(record);
                var candidate = json.readValue(record.toFile(), LegacyCandidateObserver.Observation.class);
                if (!candidate.project().equals(project)) continue;
                var goal = goalId(project, candidate.legacyGoal());
                goals.putIfAbsent(goal, new Goal(goal, Optional.empty(), specification(candidate.legacyGoal()),
                        List.of(), List.of(), GoalStatus.CANCELLED));
                var attemptId = new ExecutionAttemptId(scopedId(project, "attempt", candidate.legacyAttempt()));
                var author = new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-evolution")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                attempts.putIfAbsent(attemptId, new ExecutionAttempt(attemptId, Optional.empty(), goal, EVOLUTION,
                        author, ExecutionStatus.SUCCEEDED, candidate.capturedAt(), Optional.empty(),
                        Optional.of(candidate.capturedAt())));
                for (var baseline : candidate.baseRevisions().values()) copy(baseline.content(), legacyStore, store);
                for (var change : candidate.changes().changes()) {
                    switch (change) {
                        case ArtifactCreation creation -> copy(creation.candidate().content(), legacyStore, store);
                        case ArtifactModification modification -> copy(modification.candidate().content(), legacyStore, store);
                        default -> {}
                    }
                }
                candidates.put(candidate.id(), candidate);
                proposals.add(new MutationProposal(new MutationId(candidate.id()), goal, attemptId, author,
                        candidate.changes(), "Imported legacy candidate observation", candidate.capturedAt()));
            }
            for (var record : records) {
                if (!record.getFileName().toString().matches("evaluation-[0-9a-f-]{36}\\.json")) continue;
                requireRegular(record);
                var report = json.readValue(record.toFile(), LegacyEvaluationObserver.Observation.class);
                var candidate = candidates.get(report.candidateId());
                if (candidate == null) continue;
                try (var bytes = Files.newInputStream(record)) {
                    evidence.add(new Evidence(new EvidenceId(report.id()),
                            new EvidenceType("autobuilder", "legacy-evaluation", 1),
                            new EvidenceSubject.MutationSubject(new MutationId(candidate.id())), versions(candidate),
                            new ActorId(scopedId(project, "actor", "legacy-evaluation")), Optional.empty(),
                            store.store(bytes, "application/json"), report.observedAt()));
                }
            }
        }
        importMutationMetadata(project, goals, attempts, evidence, store);
        var root = files.getRootDir();
        var output = files.resolveSecurePath("output");
        CompileProbeWorkspace.validatePath(root.toString(), "output");
        Map<String, ArtifactRevision> baseline = new LinkedHashMap<>();
        if (Files.isDirectory(output)) {
            var inputs = CompileProbeWorkspace.inputDigests(output, roles);
            for (var entry : inputs.entrySet()) {
                var path = entry.getKey();
                var revision = capture.captureBaseline(project, path, Files.readAllBytes(output.resolve(path)), authority, at);
                if (!revision.content().digest().value().equals(entry.getValue())) {
                    throw new IOException("Published file changed during journal bootstrap: " + path);
                }
                baseline.put(path, revision);
            }
            if (!inputs.equals(CompileProbeWorkspace.inputDigests(output, roles))) {
                throw new IOException("Published inputs changed during journal bootstrap");
            }
        }
        return new LegacyStateImported(List.copyOf(goals.values()), relationships, baseline,
                List.copyOf(attempts.values()), List.copyOf(proposals), List.copyOf(evidence));
    }

    /** Retains legacy records even when their evaluated file versions were never observed. */
    private void importMutationMetadata(UUID project, Map<GoalId, Goal> goals,
                                        Map<ExecutionAttemptId, ExecutionAttempt> attempts,
                                        List<Evidence> evidence, FileContentStore store) throws IOException {
        var path = files.resolveSecurePath("mutations");
        CompileProbeWorkspace.validatePath(files.getRootDir().toString(), "mutations");
        if (!Files.isDirectory(path)) return;
        var json = KernelPersistenceJson.createMapper();
        var producer = new ActorId(scopedId(project, "actor", "legacy-mutation-snapshot"));
        try (var folders = Files.list(path)) {
            for (var folder : folders.sorted().toList()) {
                var metadata = folder.resolve("meta.json");
                if (!Files.isRegularFile(metadata)) continue;
                CompileProbeWorkspace.validatePath(path.toString(), path.relativize(metadata).toString());
                var record = Files.readAllBytes(metadata);
                var value = json.readTree(record);
                String legacyGoal = value.path("currentSubGoalId").asText(null);
                if (legacyGoal == null) legacyGoal = value.path("currentGoalId").asText(null);
                if (legacyGoal == null) continue;
                var goal = goalId(project, legacyGoal);
                goals.putIfAbsent(goal, new Goal(goal, Optional.empty(), specification(legacyGoal),
                        List.of(), List.of(), GoalStatus.CANCELLED));
                var cycle = folder.getFileName().toString();
                var legacyAttempt = value.path("lastAttemptId").asText(cycle);
                var attemptId = new ExecutionAttemptId(scopedId(project, "attempt", legacyAttempt));
                var parent = Optional.ofNullable(value.path("parentAttemptId").asText(null))
                        .map(id -> new ExecutionAttemptId(scopedId(project, "attempt", id)))
                        .filter(id -> !id.equals(attemptId));
                var recordedAt = Files.getLastModifiedTime(metadata).toInstant();
                attempts.putIfAbsent(attemptId, new ExecutionAttempt(attemptId, parent, goal, EVOLUTION, producer,
                        ExecutionStatus.SUCCEEDED, recordedAt, Optional.empty(), Optional.of(recordedAt)));
                var payload = store.store(new java.io.ByteArrayInputStream(record), "application/json");
                evidence.add(new Evidence(new EvidenceId(scopedId(project, "mutation-snapshot", cycle)),
                        new EvidenceType("autobuilder", "legacy-mutation-snapshot", 1),
                        new EvidenceSubject.GoalSubject(goal), Map.of(), producer, Optional.of(attemptId),
                        payload, recordedAt));
            }
        }
    }

    private static GoalId goalId(UUID project, String legacyId) {
        return new GoalId(scopedId(project, "goal", legacyId));
    }

    private static GoalSpecification specification(String description) {
        return new GoalSpecification("Legacy goal", description == null || description.isBlank()
                ? "Imported legacy goal" : description, Set.of(), List.of());
    }

    private static void requireRegular(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.isSymbolicLink(path)) throw new IOException("Invalid legacy record: " + path);
    }

    private static void copy(ContentReference reference, FileContentStore source, FileContentStore store) throws IOException {
        try (var input = source.retrieve(reference.id())) {
            var stored = store.store(input, reference.mediaType());
            if (!stored.equals(reference)) throw new IOException("Legacy content does not match " + reference.id());
        }
    }

    private static Map<ArtifactId, ArtifactVersion> versions(LegacyCandidateObserver.Observation candidate) {
        var versions = new HashMap<ArtifactId, ArtifactVersion>();
        for (var change : candidate.changes().changes()) {
            switch (change) {
                case ArtifactCreation creation ->
                        versions.put(change.artifactId(), creation.candidate().reference().version());
                case ArtifactModification modification ->
                        versions.put(change.artifactId(), modification.candidate().reference().version());
                default -> {}
            }
        }
        return versions;
    }
}
