package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalType;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyJournalAcceptanceTest {
    @TempDir Path project;

    @Test
    void commitsAcceptanceSynchronouslyAndDeduplicatesOnReopen() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var result = new LegacyJournalAcceptance(fixture.kernel()).record(fixture.candidate(), fixture.report());
        assertThat(result).isInstanceOf(SubmissionResult.Committed.class);
        long revision = ((SubmissionResult.Committed) result).revision();
        var reopened = new LegacyProjectKernel(fixture.files());
        var state = reopened.open("root", "Objective");
        assertThat(state.revision()).isEqualTo(revision);
        assertThat(state.mutations().get(new MutationId(fixture.candidate().id())).status())
                .isEqualTo(MutationStatus.ACCEPTED);
        assertThat(new LegacyJournalAcceptance(reopened).record(fixture.candidate(), fixture.report()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, retry -> {
                    assertThat(retry.duplicate()).isTrue();
                    assertThat(retry.revision()).isEqualTo(revision);
                });
        assertThat(reopened.open("root", "Objective")).isEqualTo(state);
        assertThat(project.resolve("output/Ledger.txt")).hasContent("baseline");
    }

    @Test
    void staleBaseHasDurableEvidenceButNoAcceptance() throws Exception {
        var fixture = fixture("obsolete", BuildResult.COMPILE_OK);
        var result = new LegacyJournalAcceptance(fixture.kernel()).record(fixture.candidate(), fixture.report());
        assertDenied(result, RejectionCode.STALE_ARTIFACT_VERSION);
        assertThat(fixture.kernel().open("root", "Objective").mutations()
                .get(new MutationId(fixture.candidate().id())).status()).isEqualTo(MutationStatus.PROPOSED);
        assertThat(fixture.kernel().open("root", "Objective").evidence()).hasSize(1);
    }

    @Test
    void failedProbeDoesNotGetAcceptedEvenWithAPassingPackageObservation() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_ERROR);
        var acceptance = new LegacyJournalAcceptance(fixture.kernel());
        assertDenied(acceptance.record(fixture.candidate(), fixture.report()), RejectionCode.INSUFFICIENT_EVIDENCE);
        var before = fixture.kernel().open("root", "Objective").revision();
        assertDenied(acceptance.record(fixture.candidate(), fixture.report()), RejectionCode.INSUFFICIENT_EVIDENCE);
        assertThat(fixture.kernel().open("root", "Objective").revision()).isEqualTo(before);
    }

    private static void assertDenied(SubmissionResult result, RejectionCode code) {
        assertThat(result).isInstanceOfSatisfying(SubmissionResult.Denied.class, denied ->
                assertThat(denied.rejection().violations()).anyMatch(violation -> violation.code() == code));
    }

    private Fixture fixture(String base, BuildResult result) throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var kernel = new LegacyProjectKernel(files);
        var goal = new GoalEntity("root", "Objective", "system", GoalType.GOAL, null);
        kernel.open("root", "Objective", List.of(goal));
        var observations = new LegacyCandidateObserver(files);
        var directory = observations.storageDirectory();
        var capture = new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));
        var projectId = LegacyKernelIdentity.projectId(project.toRealPath());
        var at = Instant.now();
        var baselines = Map.of("Ledger.txt", capture.captureBaseline(projectId, "Ledger.txt",
                base.getBytes(StandardCharsets.UTF_8), ActorId.random(), at));
        var changes = capture.capture(projectId, baselines, Map.of("Ledger.txt", "candidate".getBytes(StandardCharsets.UTF_8)),
                ActorId.random(), at).orElseThrow();
        var candidate = new LegacyCandidateObserver.Observation(UUID.randomUUID(), projectId, "root", "cycle", at,
                baselines, changes, null);
        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), candidate.id(), "cycle", at,
                new BuildOutcome(result, "", 1, "compile", "cycle"), null, List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = directory.resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        return new Fixture(files, kernel, candidate, report);
    }

    private record Fixture(FileService files, LegacyProjectKernel kernel,
                           LegacyCandidateObserver.Observation candidate, Path report) {}
}
