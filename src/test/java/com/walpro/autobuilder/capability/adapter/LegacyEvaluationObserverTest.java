package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.analysis.diff.ProjectDiffResult;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService.ProbeResult;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        observer = new LegacyEvaluationObserver(files, candidates);

        context = CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("output")
                .lastAttemptId("attempt-1")
                .currentSubGoalId("subgoal")
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation("file.txt", "after")), List.of(), "", ""))
                .projectDiff(new ProjectDiffResult(null, Map.of("file.txt", "after"), Set.of()))
                .build();
        context = context.withKernelCandidateObservationId(candidates.observe(context).orElseThrow());
    }

    @Test
    void recordsBuildAndModelReportsAgainstAnExactCandidate() throws Exception {
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "after");

        var id = observer.record(candidate, context, stagedProbe(), model, List.of(),
                MutationAcceptanceState.REJECTED).orElseThrow();
        var report = KernelPersistenceJson.createMapper().readValue(
                project.resolve("meta/kernel-shadow/evaluation-" + id + ".json").toFile(),
                LegacyEvaluationObserver.Observation.class
        );
        assertThat(report.candidateId()).isEqualTo(candidate.id());
        assertThat(report.build()).isEqualTo(build);
        assertThat(report.modelOutcome()).isEqualTo(model);
        assertThat(report.verdict()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(Files.readString(project.resolve("output/file.txt"))).isEqualTo("after");
    }

    @Test
    void skipsWrongGoalChangedBaseDifferentDiffAndUnverifiableProbe() throws Exception {
        assertThat(observer.beforeProbe(context.withCurrentSubGoalId("another"))).isEmpty();
        var candidate = observer.beforeProbe(context).orElseThrow();
        Files.writeString(project.resolve("output/file.txt"), "unrelated");
        assertThat(observer.beforeProbe(context)).isEmpty();
        assertThat(observer.record(candidate, context, stagedProbe(), model, List.of(),
                MutationAcceptanceState.ACCEPTED)).isEmpty();

        Files.writeString(project.resolve("output/file.txt"), "after");
        var differentDiff = context.withProjectDiff(new ProjectDiffResult(null, Map.of("file.txt", "different"), Set.of()));
        assertThat(observer.record(candidate, differentDiff, stagedProbe(), model, List.of(),
                MutationAcceptanceState.ACCEPTED)).isEmpty();
        assertThat(observer.record(candidate, context, new ProbeResult(build, null), model, List.of(),
                MutationAcceptanceState.ACCEPTED)).isEmpty();
    }

    private ProbeResult stagedProbe() {
        return new ProbeResult(build, new MergeRollbackPoint("cycle-1-probe", Map.of("file.txt", "before"), Set.of()));
    }
}
