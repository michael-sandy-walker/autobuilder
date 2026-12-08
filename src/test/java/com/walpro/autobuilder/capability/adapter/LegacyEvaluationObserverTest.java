package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.analysis.diff.ProjectDiffResult;
import com.walpro.autobuilder.core.build.BuildErrorClassifier.Kind;
import com.walpro.autobuilder.core.build.inject.FixProposal;
import com.walpro.autobuilder.core.build.inject.InjectorFixRecord;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService.ProbeResult;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyEvaluationObserverTest {
    @TempDir
    Path project;

    private LegacyEvaluationObserver observer;
    private CycleContextData context;
    private final EvaluationOutcome model = new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED,
            GoalProgressState.NOT_EVALUATED, "model opinion", null);
    private final BuildOutcome build = new BuildOutcome(BuildResult.COMPILE_OK, "", 10, "mvn compile", "cycle-1-probe");

    @BeforeEach
    void captureCandidate() throws Exception {
        Files.createDirectories(project.resolve("output"));
        Files.createDirectories(project.resolve("mutations/cycle-1"));
        Files.writeString(project.resolve("output/file.txt"), "before");
        Files.writeString(project.resolve("mutations/cycle-1/file.txt"), "after");
        var files = new FileService(project.toString(), new ObjectMapper());
        var candidates = new LegacyCandidateObserver(files);
        observer = new LegacyEvaluationObserver(files, candidates, new LegacyShadowAcceptance(candidates));

        context = CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("output")
                .lastAttemptId("attempt-1")
                .currentSubGoalId("subgoal")
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation("file.txt", "after")), List.of(), "", ""))
                .projectDiff(new ProjectDiffResult(null, Map.of("file.txt", "after"), Set.of()))
                .build();
        context = context.withKernelCandidateObservationId(RecordedCandidates.record(candidates, context).orElseThrow());
    }

    @Test
    void recordsBuildAndModelReportsAgainstAnExactCandidate() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");

        var id = observer.record(candidate, context, stagedProbe(), model, List.of(),
                MutationAcceptanceState.REJECTED, null).orElseThrow();
        var report = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/evaluation-" + id + ".json").toFile(),
                LegacyEvaluationObserver.Observation.class
        );
        assertThat(report.candidateId()).isEqualTo(candidate.id());
        assertThat(report.build()).isEqualTo(build);
        assertThat(report.modelOutcome()).isEqualTo(model);
        assertThat(report.verdict()).isEqualTo(MutationAcceptanceState.REJECTED);
        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class
        );
        assertThat(comparison.kernelAccepted()).isTrue();
        assertThat(comparison.disagrees()).isTrue();
        var journal = new com.walpro.autobuilder.persistence.FileEventJournal(
                project.resolve("meta/kernel-shadow/decision-events-" + id + ".json")
        );
        assertThat(journal.readAfter(0, 10)).extracting(event -> event.eventType())
                .containsExactly("MutationProposed", "MutationAccepted");
        assertThat(Files.readString(project.resolve("output/file.txt"))).isEqualTo("after");
    }

    @Test
    void skipsWrongGoalChangedBaseDifferentDiffAndUnverifiableProbe() throws Exception {
        assertThat(observer.beforeProbe(context.withCurrentSubGoalId("another"))).isEmpty();
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "unrelated");
        assertThat(observer.beforeProbe(context)).isEmpty();
        assertThat(observer.record(candidate, context, stagedProbe(), model, List.of(),
                MutationAcceptanceState.ACCEPTED, null)).isEmpty();

        Files.writeString(project.resolve("output/file.txt"), "after");
        var differentDiff = context.withProjectDiff(new ProjectDiffResult(null, Map.of("file.txt", "different"), Set.of()));
        assertThat(observer.record(candidate, differentDiff, stagedProbe(), model, List.of(),
                MutationAcceptanceState.ACCEPTED, null)).isEmpty();
        assertThat(observer.record(candidate, context, new ProbeResult(build, null), model, List.of(),
                MutationAcceptanceState.ACCEPTED, null)).isEmpty();
    }

    @Test
    void reportsADeterministicDefectAsAShadowRejectionEvenIfLegacyAccepted() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");
        var defect = com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion.ofDefectWithScore(
                "defect", 0.9, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED,
                "reported defect", 0.2
        );
        var id = observer.record(candidate, context, stagedProbe(), model, List.of(defect),
                MutationAcceptanceState.ACCEPTED, null).orElseThrow();

        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class
        );
        assertThat(comparison.kernelAccepted()).isFalse();
        assertThat(comparison.disagrees()).isTrue();
        assertThat(comparison.violations()).extracting(violation -> violation.message()).containsExactly("reported defect");
        assertThat(Files.readString(project.resolve("output/file.txt"))).isEqualTo("after");
    }

    @Test
    void comparesAFailedProbeAgainstBytesSeenBeforeRollback() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        assertThat(observer.matchBuildInput(context)).isNull();
        Files.writeString(project.resolve("output/file.txt"), "after");
        var witnessed = observer.matchBuildInput(context);
        assertThat(witnessed).isEqualTo(candidate.id());
        Files.writeString(project.resolve("output/file.txt"), "before");

        var failure = new BuildOutcome(BuildResult.COMPILE_ERROR, "failed", 10, "mvn compile", "cycle-1-probe");
        var unmatched = new ProbeResult(failure, null, List.of(), null, java.util.UUID.randomUUID());
        assertThat(observer.record(candidate, context, unmatched, null, List.of(), MutationAcceptanceState.REJECTED, null))
                .isEmpty();
        var failed = new ProbeResult(failure, null, List.of(), null, witnessed);
        var id = observer.record(candidate, context, failed, null, List.of(), MutationAcceptanceState.REJECTED, null)
                .orElseThrow();

        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class
        );
        assertThat(comparison.kernelAccepted()).isFalse();
        assertThat(comparison.disagrees()).isFalse();
        assertThat(Files.readString(project.resolve("output/file.txt"))).isEqualTo("before");
    }

    @Test
    void measuredSuiteProgressCanOutweighAModelRejection() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");
        var negative = new EvaluationOutcome(0.2, MutationAcceptanceState.REJECTED,
                GoalProgressState.NOT_EVALUATED, "model opinion", null);
        var delta = new com.walpro.autobuilder.core.build.TestRunGate.Delta("BETTER", 7, 9, 0, 2);
        var id = observer.record(candidate, context, stagedProbe(), negative, List.of(),
                MutationAcceptanceState.REJECTED, delta).orElseThrow();

        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class
        );
        assertThat(comparison.kernelAccepted()).isTrue();
        assertThat(comparison.disagrees()).isTrue();
    }

    @Test
    void successfulReprobeGetsItsOwnManifestLinkedToTheOriginalCandidate() throws Exception {
        var original = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "repaired");
        Files.writeString(project.resolve("output/helper.txt"), "new helper");
        var revised = context.withProjectDiff(new ProjectDiffResult(
                null, Map.of("file.txt", "repaired", "helper.txt", "new helper"), Set.of()));
        var rollback = new MergeRollbackPoint("cycle-1-probe",
                Map.of("file.txt", "before", "helper.txt", ""), Set.of("helper.txt"));
        var fixes = List.of(new FixProposal(
                List.of(new FileMutation("file.txt", "repaired"), new FileMutation("helper.txt", "new helper")),
                new InjectorFixRecord("test-repair", Kind.CANNOT_FIND_SYMBOL, "Helper",
                        List.of("file.txt", "helper.txt"), "test fix")
        ));
        var probe = new ProbeResult(build, rollback, fixes);
        var derived = observer.afterReprobe(original, revised, probe).orElseThrow();

        assertThat(derived.id()).isNotEqualTo(original.id());
        assertThat(derived.priorCandidateId()).isEqualTo(original.id());
        assertThat(derived.changes().changes()).hasSize(2);
        assertThat(observer.record(original, revised, probe, model, List.of(),
                MutationAcceptanceState.ACCEPTED, null)).isEmpty();
        var evaluationId = observer.record(derived, revised, probe, model, List.of(),
                MutationAcceptanceState.ACCEPTED, null).orElseThrow();
        var report = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/evaluation-" + evaluationId + ".json").toFile(),
                LegacyEvaluationObserver.Observation.class);
        assertThat(report.candidateId()).isEqualTo(derived.id());

        Files.writeString(project.resolve("output/helper.txt"), "changed after build");
        assertThat(observer.afterReprobe(original, revised, probe)).isEmpty();
        assertThat(observer.record(derived, revised, probe, model, List.of(),
                MutationAcceptanceState.ACCEPTED, null)).isEmpty();
    }

    /**
     * T4-MG: field run 2026-12-08_14-37-45, cycle-1796737936010 -- the evolution rewrote 14 files, five of them byte for
     * byte as they were, so the candidate changes 9. The probe's rollback point holds all 14; the re-probe match asked
     * the two path sets to be equal, matched nothing, recorded no evidence, and the journal refused a repaired
     * candidate the model scored 0.87 ({@code REPROBE_UNMATCHED}). A path the probe rewrote unchanged is no change.
     */
    @Test
    void aRepairedCandidateMatchesWhenTheProbeAlsoRewroteFilesUnchanged() throws Exception {
        Files.writeString(project.resolve("output/same.txt"), "same");
        var original = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "repaired");
        var revised = context.withProjectDiff(new ProjectDiffResult(null, Map.of("file.txt", "repaired"), Set.of()));
        var rollback = new MergeRollbackPoint("cycle-1-probe",
                Map.of("file.txt", "before", "same.txt", "same"), Set.of());
        var fixes = List.of(new FixProposal(List.of(new FileMutation("file.txt", "repaired")),
                new InjectorFixRecord("test-repair", Kind.CANNOT_FIND_SYMBOL, "Helper", List.of("file.txt"), "test fix")));
        var probe = new ProbeResult(build, rollback, fixes);

        var derived = observer.afterReprobe(original, revised, probe).orElseThrow();
        assertThat(derived.changes().changes()).hasSize(1);

        Files.writeString(project.resolve("output/same.txt"), "edited behind the diff");
        assertThat(observer.afterReprobe(original, revised, probe))
                .as("a rewritten path that differs from its original is a change the diff does not show").isEmpty();
    }

    @Test
    void replaysAWeightedRejectionEvenWhenTheRecordedLegacyVerdictWasAccepted() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");
        var opinion = com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion.of(
                "weighted-veto", 0.8, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED, "veto");
        var id = observer.record(candidate, context, stagedProbe(), model, List.of(opinion),
                MutationAcceptanceState.ACCEPTED, null).orElseThrow();

        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class
        );
        assertThat(comparison.kernelAccepted()).isFalse();
        assertThat(comparison.disagrees()).isTrue();
    }

    @Test
    void replaysAnArchivedSplitVotePatternWithNoNamedOverride() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");
        var rejection = com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion.of(
                "ProblemReductionHeuristic", 0.85, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED, "regression");
        var acceptance = com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion.of(
                "DeterministicScoreHeuristic", 0.65, MutationAcceptanceState.ACCEPTED, GoalProgressState.NOT_EVALUATED, "score");
        var id = observer.record(candidate, context, stagedProbe(), model, List.of(rejection, acceptance),
                MutationAcceptanceState.REJECTED, null).orElseThrow();

        var comparison = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/comparison-" + id + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class);
        assertThat(comparison.kernelAccepted()).isFalse();
        assertThat(comparison.disagrees()).isFalse();
    }

    @Test
    void retainsCoverageForAnEvaluationWithoutAMatchingCandidate() throws Exception {
        observer.recordDecision(null, context, stagedProbe(), model, List.of(),
                MutationAcceptanceState.REJECTED, null, null);

        try (var files = Files.list(project.resolve("meta/kernel-shadow"))) {
            var coverage = files.filter(path -> path.getFileName().toString().startsWith("coverage-"))
                    .findFirst().orElseThrow();
            var row = KernelPersistenceJson.createMapper().readValue(
                    coverage.toFile(), LegacyEvaluationObserver.Coverage.class);
            assertThat(row.cycle()).isEqualTo(context.cycleName());
            assertThat(row.originalCandidateId()).isEqualTo(context.kernelCandidateObservationId());
            assertThat(row.evaluationId()).isNull();
            assertThat(row.reason()).isEqualTo(LegacyEvaluationObserver.CoverageReason.CANDIDATE_UNMATCHED);
        }
    }

    @ParameterizedTest
    @EnumSource(LegacyEvaluationObserver.GateStatus.class)
    void packageObservationIsRetainedWithoutOverridingRejection(LegacyEvaluationObserver.GateStatus status) throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(observer, "gateFileRoles",
                new com.walpro.autobuilder.core.build.FileRoleClassifier(
                        new com.walpro.autobuilder.core.build.BuildToolProbeProperties()));
        var candidate = observer.beforeProbe(context).orElseThrow();
        assertThat(observer.matchesStagedCandidate(candidate, context)).isFalse();
        Files.writeString(project.resolve("output/file.txt"), "after");
        assertThat(observer.matchesStagedCandidate(candidate, context)).isTrue();
        var rejected = new EvaluationOutcome(0.35, MutationAcceptanceState.REJECTED,
                GoalProgressState.NOT_EVALUATED, "model opinion", null);
        var gate = new LegacyEvaluationObserver.OriginatingGateObservation("package-gate", status, null,
                Map.of("file.txt", com.walpro.autobuilder.util.HashingUtils.hashSha256("after")), null, null);
        observer.recordDecision(candidate, context, stagedProbe(), rejected, List.of(),
                MutationAcceptanceState.REJECTED, null, gate);

        try (var files = Files.list(project.resolve("meta/kernel-shadow"))) {
            var report = files.filter(path -> path.getFileName().toString().startsWith("evaluation-"))
                    .findFirst().orElseThrow();
            var mapper = KernelPersistenceJson.createMapper();
            var evidence = mapper.readValue(report.toFile(), LegacyEvaluationObserver.Observation.class);
            var comparison = mapper.readValue(report.resolveSibling("comparison-" + evidence.id() + ".json").toFile(),
                    LegacyShadowAcceptance.Comparison.class);
            assertThat(evidence.originatingGate()).isEqualTo(gate);
            assertThat(comparison.kernelAccepted()).isFalse();
            assertThat(comparison.disagrees()).isFalse();
        }
    }

    private ProbeResult stagedProbe() {
        return new ProbeResult(build, new MergeRollbackPoint("cycle-1-probe", Map.of("file.txt", "before"), Set.of()));
    }

    @Test
    void archivedPackagingOverrideNoLongerSuppliesAcceptanceEvidence() throws Exception {
        var archive = Path.of("docs/kernel-evidence/2026-12-03/packaging-override");
        var mapper = KernelPersistenceJson.createMapper();
        var report = archive.resolve("evaluation-85a6bba8-829f-4058-ace7-65c84579d19f.json");
        var evaluation = mapper.readValue(report.toFile(), LegacyEvaluationObserver.Observation.class);
        var candidate = mapper.readValue(archive.resolve(evaluation.candidateId() + ".json").toFile(),
                LegacyCandidateObserver.Observation.class);
        assertThat(evaluation.modelOutcome().mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(evaluation.originatingGate().status()).isEqualTo(LegacyEvaluationObserver.GateStatus.PASSED);

        var candidates = new LegacyCandidateObserver(new FileService(project.toString(), new ObjectMapper()));
        new LegacyShadowAcceptance(candidates).compare(candidate, evaluation, report);
        var comparison = mapper.readValue(candidates.storageDirectory().resolve("comparison-" + evaluation.id() + ".json").toFile(),
                LegacyShadowAcceptance.Comparison.class);
        assertThat(comparison.kernelAccepted()).isFalse();
    }
}
