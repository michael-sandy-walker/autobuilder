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
        var result = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(fixture.candidate(), fixture.report());
        assertThat(result).isInstanceOf(SubmissionResult.Committed.class);
        long revision = ((SubmissionResult.Committed) result).revision();
        var reopened = new LegacyProjectKernel(fixture.files());
        var state = reopened.open("root", "Objective");
        assertThat(state.revision()).isEqualTo(revision);
        assertThat(state.mutations().get(new MutationId(fixture.candidate().id())).status())
                .isEqualTo(MutationStatus.ACCEPTED);
        assertThat(new LegacyJournalAcceptance(reopened, id -> activeRoot()).record(fixture.candidate(), fixture.report()))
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
        var result = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(fixture.candidate(), fixture.report());
        assertDenied(result, RejectionCode.STALE_ARTIFACT_VERSION);
        assertThat(fixture.kernel().open("root", "Objective").mutations()
                .get(new MutationId(fixture.candidate().id())).status()).isEqualTo(MutationStatus.PROPOSED);
        assertThat(fixture.kernel().open("root", "Objective").evidence()).hasSize(1);
    }

    @Test
    void failedProbeDoesNotGetAcceptedEvenWithAPassingPackageObservation() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_ERROR);
        var acceptance = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot());
        assertDenied(acceptance.record(fixture.candidate(), fixture.report()), RejectionCode.INSUFFICIENT_EVIDENCE);
        var before = fixture.kernel().open("root", "Objective").revision();
        assertDenied(acceptance.record(fixture.candidate(), fixture.report()), RejectionCode.INSUFFICIENT_EVIDENCE);
        assertThat(fixture.kernel().open("root", "Objective").revision()).isEqualTo(before);
    }

    @Test
    void matchesOnlyTheCompleteAcceptedContributionInTheSameOrALaterCycle() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var decision = (SubmissionResult.Committed) new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot())
                .record(fixture.candidate(), fixture.report());
        var candidate = fixture.candidate();
        var observations = new LegacyCandidateObserver(fixture.files());
        var merges = new LegacyMergeObserver(fixture.files(), observations);
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalContributors",
                new LegacyJournalContributors(fixture.kernel()));
        var baseline = Map.of("Ledger.txt", candidate.baseRevisions().get("Ledger.txt").content().digest().value());
        var writes = Map.of("cycle", Map.of("Ledger.txt", "candidate"));
        var sameCycle = staged(candidate, "cycle");
        merges.recordManifest(sameCycle, baseline, Map.of(), writes, Map.of());
        var same = readWitness(observations, sameCycle);
        assertThat(same.unmatched()).isEmpty();
        assertThat(same.matched().get("cycle").acceptanceRevision()).isEqualTo(decision.revision());

        var reopened = new LegacyProjectKernel(fixture.files());
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalContributors",
                new LegacyJournalContributors(reopened));
        var later = staged(candidate, "later-cycle");
        merges.recordManifest(later, baseline, Map.of(), writes, Map.of());
        assertThat(readWitness(observations, later)).isEqualTo(same);

        var changed = staged(candidate, "changed-cycle");
        merges.recordManifest(changed, baseline, Map.of(), Map.of("cycle", Map.of("Ledger.txt", "altered")), Map.of());
        assertThat(readWitness(observations, changed).unmatched()).containsExactly("cycle");
        var stale = staged(candidate, "stale-cycle");
        merges.recordManifest(stale, Map.of("Ledger.txt", "obsolete"), Map.of(), writes, Map.of());
        assertThat(readWitness(observations, stale).unmatched()).containsExactly("cycle");
        var extra = staged(candidate, "extra-cycle");
        merges.recordManifest(extra, baseline, Map.of(), writes, Map.of("cycle", java.util.Set.of("Other.txt")));
        assertThat(readWitness(observations, extra).unmatched()).containsExactly("cycle");
    }

    private static LegacyMergeObserver.Staged staged(LegacyCandidateObserver.Observation candidate, String mergeCycle) {
        return new LegacyMergeObserver.Staged(UUID.randomUUID(), candidate.project(), ActorId.random(), mergeCycle,
                java.util.Set.of("cycle"), java.util.Set.of("Ledger.txt"), candidate.baseRevisions(),
                java.util.Optional.of(candidate.changes()), Instant.now());
    }

    private static LegacyJournalContributors.Witness readWitness(
            LegacyCandidateObserver observations, LegacyMergeObserver.Staged staged) throws Exception {
        var evidence = observations.storageDirectory().resolve("merge-kernel-contributors-" + staged.id() + ".json");
        return com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson.createMapper()
                .readValue(evidence.toFile(), LegacyJournalContributors.Witness.class);
    }

    @Test
    void importsGoalsPlannedSinceBootstrapAndRefusesAClosedLegacyGoal() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var original = fixture.candidate();
        var candidate = new LegacyCandidateObserver.Observation(original.id(), original.project(), "child",
                original.legacyAttempt(), original.capturedAt(), original.baseRevisions(), original.changes(), null);
        var child = new GoalEntity("child", "New subgoal", "planner", GoalType.SUBGOAL, "root");
        var middle = new GoalEntity("middle", "Intermediate scope", "planner", GoalType.SUBGOAL, "root");
        child.setParentId("middle");
        var adapter = new LegacyJournalAcceptance(fixture.kernel(), Map.of("child", child, "middle", middle)::get);

        assertThat(adapter.record(candidate, fixture.report())).isInstanceOf(SubmissionResult.Committed.class);
        var state = fixture.kernel().open("root", "Objective");
        var stored = state.mutations().get(new MutationId(candidate.id()));
        assertThat(state.findGoal(stored.goalId()).orElseThrow().specification().objective())
                .isEqualTo("New subgoal");
        assertThat(state.goals()).hasSize(3);
        child.markCompleted();
        assertDenied(adapter.record(candidate, fixture.report()), RejectionCode.GOAL_NOT_ACTIVE);
        assertThat(fixture.kernel().open("root", "Objective").revision()).isEqualTo(state.revision());
    }

    private static GoalEntity activeRoot() {
        return new GoalEntity("root", "Objective", "system", GoalType.GOAL, null);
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
        var projectId = LegacyKernelIdentity.projectId(LegacyKernelIdentity.identityOf(new FileService(project.toString(), new ObjectMapper())));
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
