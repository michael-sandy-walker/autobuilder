package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion;
import com.walpro.autobuilder.core.build.BootGate;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService.ProbeResult;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.build.PackageGate;
import com.walpro.autobuilder.core.build.TestRunGate;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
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
@ConditionalOnExpression("${autobuilder.kernel.shadow-enabled:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
public class LegacyEvaluationObserver {
    private final FileService files;
    private final LegacyCandidateObserver candidates;
    private final LegacyShadowAcceptance comparison;

    @Autowired(required = false)
    private LegacyJournalAcceptance journalAcceptance;

    @Autowired(required = false)
    private FileRoleClassifier gateFileRoles;

    public LegacyEvaluationObserver(
            FileService files, LegacyCandidateObserver candidates, @org.springframework.lang.Nullable LegacyShadowAcceptance comparison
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

    /** Identifies the exact candidate seen by the first compiler invocation, before any rollback. */
    public UUID matchBuildInput(CycleContextData context) {
        UUID id = context.kernelCandidateObservationId();
        if (id == null) {
            return null;
        }
        try {
            var candidate = candidates.load(id);
            if (candidate.isPresent() && matchesInputs(candidate.get(), context,
                    new FileContentStore(candidates.storageDirectory().resolve("content")))) {
                return id;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to match kernel build input for cycle {}: {}", context.cycleName(), e.toString());
        }
        return null;
    }

    public Optional<LegacyCandidateObserver.Observation> afterReprobe(
            LegacyCandidateObserver.Observation original, CycleContextData context, ProbeResult probe
    ) {
        if (probe.outcome().result() != BuildResult.COMPILE_OK) {
            return Optional.empty();
        }
        try {
            return candidates.observeReprobe(original, context, probe.rollbackPoint());
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture repaired kernel candidate for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    /** Matches the candidate immediately before an originating gate can run or repair it. */
    public boolean matchesStagedCandidate(LegacyCandidateObserver.Observation candidate, CycleContextData context) {
        try {
            return matchesInputs(candidate, context, new FileContentStore(candidates.storageDirectory().resolve("content")));
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to match gate input for cycle {}: {}", context.cycleName(), e.toString());
            return false;
        }
    }

    /** Records the comparison coverage of each completed evaluation, including missing evidence. */
    /**
     * T4-MG: the journal's answer on a candidate, and why when it is no: the violations it stated, or the reason no
     * evidence could be recorded for it.
     */
    public record JournalVerdict(boolean accepted, List<String> reasons) {
        public JournalVerdict {
            reasons = List.copyOf(reasons);
        }
    }

    public JournalVerdict recordDecision(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, ProbeResult probe,
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> opinions, MutationAcceptanceState verdict,
            TestRunGate.Delta testDelta, OriginatingGateObservation originatingGate
    ) {
        var recorded = candidate == null ? Optional.<RecordedEvaluation>empty()
                : record(candidate, context, probe, modelOutcome, opinions, verdict, testDelta, originatingGate);
        var evaluation = recorded.map(RecordedEvaluation::id);
        try {
            var directory = candidates.storageDirectory();
            var id = UUID.randomUUID();
            var reason = coverageReason(candidate, context, probe, evaluation);
            var coverage = new Coverage(id, context.cycleName(), context.lastAttemptId(),
                    context.kernelCandidateObservationId(), candidate == null ? null : candidate.id(),
                    evaluation.orElse(null), verdict, probe == null || probe.outcome() == null
                            ? null : probe.outcome().result(), reason, Instant.now());
            candidates.writeObservation(directory.resolve("coverage-" + id + ".json"), coverage);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture kernel comparison coverage for cycle {}: {}", context.cycleName(), e.toString());
        }
        if (recorded.isEmpty()) {
            return new JournalVerdict(false, List.of("no evidence could be recorded for the candidate ("
                    + coverageReason(candidate, context, probe, Optional.empty()) + ")"));
        }
        return new JournalVerdict(recorded.get().journalAccepted(), recorded.get().refusal());
    }

    private CoverageReason coverageReason(
            LegacyCandidateObserver.Observation candidate, CycleContextData context,
            ProbeResult probe, Optional<UUID> evaluation
    ) {
        if (evaluation.isPresent()) return CoverageReason.EVIDENCE_RECORDED;
        if (probe == null || probe.outcome() == null || probe.outcome().result() == BuildResult.SKIPPED) {
            return CoverageReason.NO_FRESH_PROBE;
        }
        if (candidate == null) {
            if (context.kernelCandidateObservationId() == null) return CoverageReason.NO_CAPTURED_CANDIDATE;
            return probe.appliedFixes().isEmpty() ? CoverageReason.CANDIDATE_UNMATCHED : CoverageReason.REPROBE_UNMATCHED;
        }
        return CoverageReason.EVIDENCE_UNMATCHED;
    }

    public enum CoverageReason {
        EVIDENCE_RECORDED,
        NO_FRESH_PROBE,
        NO_CAPTURED_CANDIDATE,
        CANDIDATE_UNMATCHED,
        REPROBE_UNMATCHED,
        EVIDENCE_UNMATCHED
    }

    public record Coverage(
            UUID id, String cycle, String attempt, UUID originalCandidateId, UUID candidateId, UUID evaluationId,
            MutationAcceptanceState legacyVerdict, BuildResult probe, CoverageReason reason, Instant observedAt
    ) {}

    Optional<UUID> record(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, ProbeResult probe,
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> opinions, MutationAcceptanceState verdict,
            TestRunGate.Delta testDelta
    ) {
        return record(candidate, context, probe, modelOutcome, opinions, verdict, testDelta, null)
                .map(RecordedEvaluation::id);
    }

    private record RecordedEvaluation(UUID id, boolean journalAccepted, List<String> refusal) {}

    private Optional<RecordedEvaluation> record(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, ProbeResult probe,
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> opinions, MutationAcceptanceState verdict,
            TestRunGate.Delta testDelta, OriginatingGateObservation originatingGate
    ) {
        if (probe == null || probe.outcome() == null) {
            return Optional.empty();
        }
        UUID expectedOrigin = probe.appliedFixes().isEmpty() ? candidate.id() : candidate.priorCandidateId();
        if (expectedOrigin == null || !expectedOrigin.equals(context.kernelCandidateObservationId())) {
            return Optional.empty();
        }
        var result = probe.outcome().result();
        boolean failedProbe = result == BuildResult.COMPILE_ERROR && !probe.filesOnDisk()
                && candidate.id().equals(probe.kernelBuildCandidateId());
        boolean compiled = result == BuildResult.COMPILE_OK && probe.filesOnDisk() && modelOutcome != null;
        if (!compiled && !failedProbe) {
            return Optional.empty();
        }
        try {
            var directory = candidates.storageDirectory();
            if (compiled && !matchesInputs(candidate, context, new FileContentStore(directory.resolve("content")))) {
                return Optional.empty();
            }

            if (originatingGate != null && !originatingGate.inputs().isEmpty()
                    && (gateFileRoles == null || !originatingGate.inputs().equals(
                    CompileProbeWorkspace.inputDigests(
                            files.resolveSecurePath(context.outputPath()), gateFileRoles)))) {
                originatingGate = new OriginatingGateObservation(originatingGate.gate(), GateStatus.UNVERIFIED,
                        originatingGate.blocker(), originatingGate.inputs(), originatingGate.boot(), originatingGate.suite());
            }

            var observation = new Observation(UUID.randomUUID(), candidate.id(), context.cycleName(),
                    Instant.now(), probe.outcome(), modelOutcome, opinions, verdict, testDelta, originatingGate);
            var report = directory.resolve("evaluation-" + observation.id() + ".json");
            candidates.writeObservation(report, observation);
            if (comparison != null) comparison.compare(candidate, observation, report);
            boolean journalAccepted = false;
            List<String> refusal = List.of("the project journal is not recording decisions");
            if (journalAcceptance != null) {
                try {
                    var submitted = journalAcceptance.record(candidate, report);
                    journalAccepted = submitted instanceof SubmissionResult.Committed;
                    refusal = submitted instanceof SubmissionResult.Denied denied
                            ? denied.rejection().violations().stream().map(v -> v.message()).toList() : List.of();
                } catch (IOException | RuntimeException e) {
                    log.warn("Unable to record project journal decision for {}: {}", candidate.id(), e.toString());
                    refusal = List.of("the decision could not be recorded: " + e.getMessage());
                }
            }
            return Optional.of(new RecordedEvaluation(observation.id(), journalAccepted, refusal));
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to capture kernel evaluation for cycle {}: {}", context.cycleName(), e.toString());
            return Optional.empty();
        }
    }

    /** UNVERIFIED records the legacy check without supplying evidence for shadow replay. */
    public enum GateStatus { PASSED, FAILED, UNVERIFIED }

    public record OriginatingGateObservation(String gate, GateStatus status, String blocker,
                                             Map<String, String> inputs, BootMeasurement boot,
                                             TestRunGate.CandidateSuite suite) {
        public OriginatingGateObservation(String gate, GateStatus status, String blocker) {
            this(gate, status, blocker, Map.of(), null, null);
        }

        public OriginatingGateObservation {
            inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
        }

        public boolean supportsAcceptance() {
            if (status != GateStatus.PASSED || blocker != null) return false;
            return switch (gate) {
                case "boot-gate" -> !inputs.isEmpty() && boot != null && boot.passed();
                case "test-gate" -> !inputs.isEmpty() && suite != null
                        && inputs.equals(suite.verifiedInputs()) && suite.measuredPass()
                        && java.util.Collections.disjoint(inputs.keySet(), suite.placedInputs().keySet());
                default -> false;
            };
        }
    }

    public record BootMeasurement(PackageGate.PackageObservation packaging,
                                  BootGate.BootObservation launch,
                                  List<String> requiredCriteria) {
        public BootMeasurement {
            requiredCriteria = List.copyOf(requiredCriteria);
        }

        /**
         * The candidate packaged as it is, launched, served and had nothing refuted -- the claim a boot-gate item makes.
         * T4-MG (2026-12-08, at the user's word): every required criterion observed passing is no longer demanded. Some
         * can never be observed (shapes no probe can ask, criteria mis-read from the specification), so a fix for a
         * boot-gate item could never be accepted through its gate: cycle-1796737681730 packaged clean, served, refuted
         * nothing, observed 16 of 23 and was refused. A criterion a look did judge and found wrong still refutes the
         * launch ({@code servesCleanly}). {@code requiredCriteria} stays in the record as what was asked.
         */
        public boolean passed() {
            return packaging.buildResult() == BuildResult.COMPILE_OK && packaging.blocker().isEmpty()
                    && !packaging.repairedInput() && launch.servesCleanly();
        }
    }

    private boolean matchesInputs(
            LegacyCandidateObserver.Observation candidate, CycleContextData context, ArtifactStore store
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
            try (var content = store.retrieve(write.getValue())) {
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
            EvaluationOutcome modelOutcome, List<HeuristicOpinion> heuristicOpinions, MutationAcceptanceState verdict,
            TestRunGate.Delta testDelta, OriginatingGateObservation originatingGate
    ) {
        public Observation {
            heuristicOpinions = List.copyOf(heuristicOpinions);
        }
    }
}
