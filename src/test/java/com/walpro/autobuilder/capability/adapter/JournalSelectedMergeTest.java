package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.merge.MergeAgent;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import com.walpro.autobuilder.core.build.BuildErrorClassifierAgent;
import com.walpro.autobuilder.core.build.BuildExecutor;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.TestBuildToolRegistry;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.merge.RolledBackReport;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalType;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.walpro.autobuilder.capability.adapter.LegacyProjectKernelFixture.legacyKernel;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The merge agent driven by journal verdicts: a candidate it cannot publish is retried a bounded number of times. */
class JournalSelectedMergeTest {
    @TempDir Path project;

    @Test
    void aMergeWhoseBuildNeverFinishesRetiresItsCandidateOnTheLastAttempt() throws Exception {
        assertRetiredAfterFailedAttempts(fixture(BuildResult.TIMEOUT));
    }

    @Test
    void aWorkspaceThatCannotBeOpenedDoesNotAbortTheCycleOrRetryForever() throws Exception {
        var fixture = fixture(BuildResult.COMPILE_OK);
        Files.createSymbolicLink(project.resolve("output/unsupported-link"), Path.of("missing"));

        assertRetiredAfterFailedAttempts(fixture);
    }

    private void assertRetiredAfterFailedAttempts(Fixture fixture) throws Exception {
        for (int attempt = 1; attempt <= LegacyJournalContributors.MERGE_ATTEMPTS; attempt++) {
            assertThat(fixture.collector().hasAnyVariant(context("merge-" + attempt))).isTrue();
            assertThat(fixture.agent().mergeCompletedBranch(context("merge-" + attempt)).merged()).isFalse();
            var status = fixture.kernel().view().state().mutations().get(fixture.mutation()).status();
            assertThat(status).isEqualTo(attempt < LegacyJournalContributors.MERGE_ATTEMPTS
                    ? MutationStatus.ACCEPTED : MutationStatus.REJECTED);
        }
        assertThat(fixture.kernel().view().deferrals()).containsEntry(fixture.mutation(),
                LegacyJournalContributors.MERGE_ATTEMPTS - 1);
        assertThat(fixture.collector().hasAnyVariant(context("merge-after"))).isFalse();
        assertThat(project.resolve("output/Ledger.txt")).hasContent("baseline");
    }

    @Test
    void aPublishedMergeAppliesItsCandidateWithoutCountingAnAttempt() throws Exception {
        var fixture = fixture(BuildResult.COMPILE_OK);
        var afterRollback = context("merge-1").withLastRollback(new RolledBackReport(
                "previous", List.of("DifferentFile.java"), "cannot find symbol", BuildErrorClassifier.Kind.CANNOT_FIND_SYMBOL));

        assertThat(fixture.agent().mergeCompletedBranch(afterRollback).merged()).isTrue();

        var view = fixture.kernel().view();
        assertThat(view.state().mutations().get(fixture.mutation()).status()).isEqualTo(MutationStatus.APPLIED);
        assertThat(view.deferrals()).isEmpty();
        assertThat(project.resolve("output/Ledger.txt")).hasContent("candidate");
        assertThat(fixture.collector().hasAnyVariant(context("merge-after"))).isFalse();
    }

    @Test
    void fencedMergeVerifiesTheAcceptedMutationInTheSameCycle() throws Exception {
        var fixture = fixture(BuildResult.COMPILE_OK);
        var publisher = new KernelArtifactPublisher(fixture.kernel(), fixture.files(), TestBuildToolRegistry.classifier(),
                new LegacyJournalContributors(fixture.kernel()));
        ReflectionTestUtils.setField(fixture.agent(), "kernelPublisher", publisher);

        assertThat(fixture.agent().mergeCompletedBranch(context("merge-1")).merged()).isTrue();

        var view = fixture.kernel().view();
        assertThat(view.state().mutations().get(fixture.mutation()).status()).isEqualTo(MutationStatus.VERIFIED);
        assertThat(view.state().integrations().values()).singleElement().satisfies(integration -> {
            assertThat(integration.proposal().contributors()).containsExactly(fixture.mutation());
            assertThat(integration.status()).isEqualTo(com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus.VERIFIED);
        });
        assertThat(fixture.kernel().journal().readAfter(0, 100)).extracting(event -> event.eventType())
                .containsSubsequence("MutationAccepted", "IntegrationStarted", "IntegrationCompleted", "IntegrationVerified")
                .doesNotContain("LegacyMergePublished");
        assertThat(project.resolve("output/Ledger.txt")).hasContent("candidate");

        // Simulate a restart after verification committed but before the legacy metadata was updated.
        var snapshots = new MutationSnapshotService(fixture.files(), new ObjectMapper().findAndRegisterModules());
        snapshots.writeMutationMeta(context("cycle").withMutationState(MutationAcceptanceState.REJECTED));
        var projections = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(projections.getIfAvailable()).thenReturn(snapshots);
        ReflectionTestUtils.setField(publisher, "mutationSnapshots", projections);
        publisher.recover();
        var projection = snapshots.readMutationMeta("mutations/cycle/meta.json");
        assertThat(projection.merged()).isTrue();
        assertThat(projection.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
    }

    @ParameterizedTest
    @CsvSource({"Ledger.txt, COMPILE_ERROR, 0", "pom.xml, COMPILE_OK, 1"})
    void aFailedBuildRequestsRepairWithoutPublishing(String path, BuildResult before, int buildFixAttempts) throws Exception {
        var fixture = fixture(BuildResult.COMPILE_ERROR, path);
        var baselineBuild = new BuildOutcome(before, "previous build", 1, "compile", "previous");

        var result = fixture.agent().mergeCompletedBranch(context("merge-1").withBuildOutcome(baselineBuild));

        assertThat(result.merged()).isFalse();
        assertThat(result.rolledBackThisCycle()).isTrue();
        assertThat(result.buildOutcome()).isEqualTo(baselineBuild);
        assertThat(result.lastRollback().restoredPaths()).containsExactly(path);
        assertThat(result.consecutiveBuildFixAttempts()).isEqualTo(buildFixAttempts);
        verify(fixture.goals()).addSubGoal(anyString(), contains("invalid build input"), eq(true));
        assertThat(fixture.kernel().view().state().mutations().get(fixture.mutation()).status()).isEqualTo(MutationStatus.REJECTED);
        assertThat(project.resolve("output").resolve(path)).hasContent("baseline");
    }

    @Test
    void failureRecordingAnAlreadyPublishedMergeStillSurfaces() throws Exception {
        var fixture = fixture(BuildResult.COMPILE_OK);
        doThrow(new IllegalStateException("merge history unavailable")).when(fixture.processor())
                .recordMerge(eq("Ledger.txt"), eq("merge-1"), any());

        assertThatThrownBy(() -> fixture.agent().mergeCompletedBranch(context("merge-1")))
                .isInstanceOf(IllegalStateException.class).hasMessage("merge history unavailable");

        assertThat(project.resolve("output/Ledger.txt")).hasContent("candidate");
        var view = fixture.kernel().view();
        assertThat(view.state().mutations().get(fixture.mutation()).status()).isEqualTo(MutationStatus.APPLIED);
        assertThat(view.deferrals()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailedWriteIsRetryableOnlyWhenTheBaselineIsRestored(boolean rollbackSucceeds) throws Exception {
        var fixture = fixture(BuildResult.COMPILE_OK);
        var liveFile = project.resolve("output/Ledger.txt");
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(liveFile).hasContent("candidate");
            throw new IOException("live write failed");
        }).when(fixture.files()).writeFile("output/Ledger.txt", "candidate");

        if (rollbackSucceeds) {
            assertThat(fixture.agent().mergeCompletedBranch(context("merge-1")).merged()).isFalse();
            assertThat(liveFile).hasContent("baseline");
        } else {
            doThrow(new IOException("restore failed")).when(fixture.files()).writeFileResolved(liveFile, "baseline");
            assertThatThrownBy(() -> fixture.agent().mergeCompletedBranch(context("merge-1")))
                    .isInstanceOf(IOException.class).hasMessage("live write failed")
                    .satisfies(error -> assertThat(error.getSuppressed()).singleElement()
                            .satisfies(cause -> assertThat(cause).hasMessageContaining("Live inputs differ after failed publication")));
            assertThat(liveFile).hasContent("candidate");
        }
        var view = fixture.kernel().view();
        assertThat(view.state().mutations().get(fixture.mutation()).status()).isEqualTo(MutationStatus.ACCEPTED);
        assertThat(view.deferrals()).containsEntry(fixture.mutation(), 1);
    }

    private static CycleContextData context(String cycle) {
        return CycleContextData.builder().cycleName(cycle).outputPath("output").currentSubGoalId("root")
                .currentSubGoalDescription("Objective").build();
    }

    private Fixture fixture(BuildResult mergeBuild) throws Exception {
        return fixture(mergeBuild, "Ledger.txt");
    }

    private Fixture fixture(BuildResult mergeBuild, String path) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var files = spy(new FileService(project.toString(), mapper));
        files.ensureDefaultFolders();
        files.writeFile("output/" + path, "baseline");
        var kernel = legacyKernel(files);
        kernel.open("root", "Objective", List.of(new GoalEntity("root", "Objective", "system", GoalType.GOAL, null)));

        var observations = new LegacyCandidateObserver(files);
        var capture = new CandidateManifestCapture(new FileContentStore(observations.storageDirectory().resolve("content")));
        var projectId = observations.projectId();
        var at = Instant.now();
        var base = Map.of(path, capture.captureBaseline(projectId, path,
                "baseline".getBytes(StandardCharsets.UTF_8), ActorId.random(), at));
        var changes = capture.capture(projectId, base, Map.of(path, "candidate".getBytes(StandardCharsets.UTF_8)),
                ActorId.random(), at).orElseThrow();
        var candidate = new LegacyCandidateObserver.Observation(UUID.randomUUID(), projectId, "root", "cycle", at,
                base, changes, null);
        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), candidate.id(), "cycle", at,
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        assertThat(new LegacyJournalAcceptance(kernel, id -> new GoalEntity("root", "Objective", "system", GoalType.GOAL, null))
                .record(candidate, report)).isInstanceOf(SubmissionResult.Committed.class);

        var contributors = new LegacyJournalContributors(kernel);
        var merges = new LegacyMergeObserver(files, observations);
        ReflectionTestUtils.setField(merges, "journalContributors", contributors);
        ReflectionTestUtils.setField(merges, "journalPublication", new LegacyJournalPublication(files, kernel));

        var snapshots = new MutationSnapshotService(files, mapper);
        var classifier = TestBuildToolRegistry.classifier();
        var collector = new FileVariantCollector(files, snapshots, classifier);
        ReflectionTestUtils.setField(collector, "stageMerges", true);
        ReflectionTestUtils.setField(collector, "requireJournalVerdicts", true);
        ReflectionTestUtils.setField(collector, "journalContributors", contributors);

        var build = mock(BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(build.executeIn(anyString(), anyString(), isNull()))
                .thenAnswer(call -> new BuildOutcome(mergeBuild, "[ERROR] invalid build input", 1, "compile", call.getArgument(1)));
        var processor = mock(MergeProcessor.class);
        when(processor.synthesize(eq(path), any(), anyList(), anyBoolean(), any()))
                .thenAnswer(call -> MergeResult.asMerged(call.getArgument(1), "candidate", Set.of("cycle")));
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation,
                new TestDependencyEnsurer(files));
        var goals = mock(GoalPlannerService.class);
        var errors = mock(BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call -> BuildErrorClassifier.classify(call.getArgument(0)));
        var agent = new MergeAgent(files, collector, processor, new CycleMergeTracker(files, snapshots),
                mock(MergeActionRegistrar.class), goals, build,
                new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, snapshots,
                probe, errors, fragmentation, classifier);
        ReflectionTestUtils.setField(agent, "stageMerges", true);
        ReflectionTestUtils.setField(agent, "kernelMergeObserver", merges);
        return new Fixture(kernel, collector, agent, processor, goals, files, new MutationId(candidate.id()));
    }

    private record Fixture(LegacyProjectKernel kernel, FileVariantCollector collector, MergeAgent agent, MergeProcessor processor,
                           GoalPlannerService goals, FileService files, MutationId mutation) {}
}
