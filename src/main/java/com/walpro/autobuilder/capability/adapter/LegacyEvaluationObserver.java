package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService.ProbeResult;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Records a legacy evaluation only when its input can be tied to the captured candidate. */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.shadow-enabled", havingValue = "true")
public class LegacyEvaluationObserver {
    private final FileService files;
    private final LegacyCandidateObserver candidates;
    private final LegacyShadowAcceptance comparison;

    public LegacyEvaluationObserver(
            FileService files, LegacyCandidateObserver candidates, LegacyShadowAcceptance comparison
    ) {
        this.files = files;
        this.candidates = candidates;
        this.comparison = comparison;
    }

    /** Recheck the proposal and its base before the compile probe can stage it. */
    public Optional<LegacyCandidateObserver.Observation> beforeProbe(CycleContextData context) {
        if (context.kernelCandidateObservationId() == null) {
            return Optional.empty();
        }
        try {
            var stored = candidates.load(context.kernelCandidateObservationId());
            if (stored.isEmpty()) {
                return Optional.empty();
            }
            var observation = stored.get();
            return candidates.inspect(context, observation.id(), observation.capturedAt())
                    .filter(observation::equals);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to match kernel candidate for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    public Optional<UUID> record(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, ProbeResult probe,
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> opinions, MutationAcceptanceState verdict
    ) {
        // The rollback path cannot attest what was on disk. A fixed proposal has a different manifest.
        if (probe == null || !probe.filesOnDisk() || !probe.appliedFixes().isEmpty() || probe.outcome() == null
                || probe.outcome().result() != BuildResult.COMPILE_OK || modelOutcome == null
                || !candidate.id().equals(context.kernelCandidateObservationId())) {
            return Optional.empty();
        }
        try {
            var directory = candidates.storageDirectory();
            if (!matchesInputs(candidate, context, new FileContentStore(directory.resolve("content")))) {
                return Optional.empty();
            }

            var observation = new Observation(UUID.randomUUID(), candidate.id(), context.cycleName(),
                    Instant.now(), probe.outcome(), modelOutcome, opinions, verdict);
            var report = directory.resolve("evaluation-" + observation.id() + ".json");
            candidates.writeObservation(report, observation);
            comparison.compare(candidate, observation, report);
            return Optional.of(observation.id());
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture kernel evaluation for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    private boolean matchesInputs(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, FileContentStore store
    ) throws IOException {
        var diff = context.projectDiff();
        if (diff == null || diff.changedFiles() == null || diff.deletedPaths() == null) {
            return false;
        }
        var output = files.resolveSecurePath(context.outputPath()).toRealPath();
        if (!output.startsWith(files.getRootDir().toRealPath())) {
            return false;
        }

        Map<ArtifactReference, String> basePaths = new HashMap<>();
        candidate.baseRevisions().forEach((path, revision) -> basePaths.put(revision.reference(), path));
        Map<String, ContentReference> writes = new HashMap<>();
        Set<String> deletes = new HashSet<>();
        for (var change : candidate.changes().changes()) {
            switch (change) {
                case ArtifactCreation creation ->
                        writes.put(creation.artifact().name(), creation.candidate().content());
                case ArtifactModification modification ->
                        writes.put(basePaths.get(modification.base()), modification.candidate().content());
                case ArtifactDeletion deletion -> deletes.add(basePaths.get(deletion.base()));
            }
        }
        if (!writes.keySet().equals(diff.changedFiles().keySet()) || !deletes.equals(diff.deletedPaths())) {
            return false;
        }
        for (var write : writes.entrySet()) {
            var path = write.getKey();
            try (var content = store.retrieve(write.getValue().id())) {
                byte[] expected = content.readAllBytes();
                if (!Arrays.equals(expected, diff.changedFiles().get(path).getBytes(UTF_8))
                        || candidates.readFile(output, path).filter(bytes -> Arrays.equals(expected, bytes)).isEmpty()) {
                    return false;
                }
            }
        }
        for (String path : deletes) {
            if (candidates.readFile(output, path).isPresent()) {
                return false;
            }
        }
        return true;
    }

    /** Reported legacy observations. Trust and coverage are evaluated separately. */
    public record Observation(
            UUID id, UUID candidateId, String cycle, Instant observedAt, BuildOutcome build,
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> heuristicOpinions, MutationAcceptanceState verdict
    ) {
        public Observation {
            heuristicOpinions = List.copyOf(heuristicOpinions);
        }
    }
}
