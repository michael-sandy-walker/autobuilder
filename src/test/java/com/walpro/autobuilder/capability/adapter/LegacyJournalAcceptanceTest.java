package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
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
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.walpro.autobuilder.capability.adapter.LegacyProjectKernelFixture.legacyKernel;
import static org.assertj.core.api.Assertions.assertThat;

class LegacyJournalAcceptanceTest {
    @TempDir Path project;

    @Test
    void cleanPackagePassCannotOverrideRejectionInTheJournal() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var report = com.walpro.autobuilder.persistence.KernelPersistenceJson.createMapper()
                .readValue(fixture.report().toFile(), LegacyEvaluationObserver.Observation.class);
        var packagePass = new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null,
                Map.of("Ledger.txt", com.walpro.autobuilder.util.HashingUtils.hashSha256("candidate")), null, null);
        var rejected = new EvaluationOutcome(0.35, MutationAcceptanceState.REJECTED, GoalProgressState.PROGRESSING,
                "Acceptance evidence is missing", null);
        new LegacyCandidateObserver(fixture.files()).writeObservation(fixture.report(),
                new LegacyEvaluationObserver.Observation(report.id(), report.candidateId(), report.cycle(),
                        report.observedAt(), report.build(), rejected, List.of(), MutationAcceptanceState.REJECTED, null, packagePass));

        assertDenied(new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot())
                .record(fixture.candidate(), fixture.report()), RejectionCode.INSUFFICIENT_EVIDENCE);
    }

    @Test
    void commitsAcceptanceSynchronouslyAndDeduplicatesOnReopen() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var result = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(fixture.candidate(), fixture.report());
        assertThat(result).isInstanceOf(SubmissionResult.Committed.class);
        long revision = ((SubmissionResult.Committed) result).revision();
        var reopened = legacyKernel(fixture.files());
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

        var reopened = legacyKernel(fixture.files());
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
        return com.walpro.autobuilder.persistence.KernelPersistenceJson.createMapper()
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

    @Test
    void acceptsSuccessiveEditsOfTheSamePublishedFileAcrossReopen() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var first = fixture.candidate();
        var firstDecision = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot())
                .record(first, fixture.report());
        assertThat(firstDecision).isInstanceOf(SubmissionResult.Committed.class);
        var files = fixture.files();
        var observations = new LegacyCandidateObserver(files);
        var publication = new LegacyJournalPublication(files, fixture.kernel());
        var merges = new LegacyMergeObserver(files, observations);
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalPublication", publication);
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalContributors",
                new LegacyJournalContributors(fixture.kernel()));
        var baseline = Map.of("Ledger.txt", first.baseRevisions().get("Ledger.txt").content().digest().value());
        var verified = Map.of("Ledger.txt", com.walpro.autobuilder.util.HashingUtils.hashSha256("candidate"));
        var staged = staged(first, "cycle");
        merges.recordManifest(staged, baseline, verified, Map.of("cycle", Map.of("Ledger.txt", "candidate")), Map.of());

        merges.recordPublication("output", staged, null, baseline, verified);
        var notPublished = fixture.kernel().open("root", "Objective");
        assertThat(notPublished.mutations().get(new MutationId(first.id())).status()).isEqualTo(MutationStatus.ACCEPTED);
        assertThat(notPublished.revision()).isEqualTo(((SubmissionResult.Committed) firstDecision).revision());

        files.writeFile("output/Ledger.txt", "candidate");
        merges.recordPublication("output", staged, null, baseline, verified);
        var reopened = legacyKernel(files);
        var firstPublished = reopened.open("root", "Objective");
        assertThat(firstPublished.mutations().get(new MutationId(first.id())).status()).isEqualTo(MutationStatus.APPLIED);
        merges.recordPublication("output", staged, null, baseline, verified);
        assertThat(reopened.open("root", "Objective").revision()).isEqualTo(firstPublished.revision());

        var afterRestart = new LegacyCandidateObserver(files);
        org.springframework.test.util.ReflectionTestUtils.setField(afterRestart, "journalPublication",
                new LegacyJournalPublication(files, reopened));
        // Returning to the original bytes still creates a new revision with the published predecessor.
        files.writeFile("mutations/cycle-two/Ledger.txt", "baseline");
        var context = com.walpro.autobuilder.core.lifecycle.CycleContextData.builder()
                .cycleName("cycle-two").currentGoalId("root").lastAttemptId("cycle-two").outputPath("output")
                .evolutionOutcome(new com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome(
                        List.of(new com.walpro.autobuilder.agent.evolution.model.FileMutation("Ledger.txt", "baseline")),
                        List.of(), "", "")).build();
        var second = afterRestart.inspect(context, UUID.randomUUID(), Instant.now()).orElseThrow();
        var firstRevision = second.baseRevisions().get("Ledger.txt").reference();
        assertThat(firstPublished.currentVersion(firstRevision.id())).contains(firstRevision.version());
        assertThat(firstRevision).isNotEqualTo(first.baseRevisions().get("Ledger.txt").reference());
        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), second.id(), "cycle-two", Instant.now(),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-two"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                        "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = afterRestart.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        afterRestart.writeObservation(report, evaluation);
        assertThat(new LegacyJournalAcceptance(reopened, id -> activeRoot()).record(second, report))
                .isInstanceOf(SubmissionResult.Committed.class);

        var secondStage = new LegacyMergeObserver.Staged(UUID.randomUUID(), second.project(), ActorId.random(), "cycle-two",
                java.util.Set.of("cycle-two"), java.util.Set.of("Ledger.txt"), second.baseRevisions(),
                java.util.Optional.of(second.changes()), Instant.now());
        merges.recordManifest(secondStage, verified, baseline, Map.of("cycle-two", Map.of("Ledger.txt", "baseline")), Map.of());
        files.writeFile("output/Ledger.txt", "baseline");
        merges.recordPublication("output", secondStage, null, verified, baseline);
        var state = reopened.open("root", "Objective");
        assertThat(state.mutations().get(new MutationId(second.id())).status()).isEqualTo(MutationStatus.APPLIED);
        assertThat(state.currentVersion(firstRevision.id()).orElseThrow())
                .isNotEqualTo(first.baseRevisions().get("Ledger.txt").reference().version());
    }

    @Test
    void followsLiveWritesMadeOutsideTheJournalSoTheFileCanBeProposedAgain() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var files = fixture.files();
        var observer = new LegacyCandidateObserver(files);
        org.springframework.test.util.ReflectionTestUtils.setField(observer, "journalPublication",
                new LegacyJournalPublication(files, fixture.kernel()));
        // A quarantine or restoration rewrites one file and removes another without telling the journal.
        files.writeFile("output/Notes.txt", "kept");
        files.writeFile("mutations/setup/Notes.txt", "edited");
        var setup = observer.inspect(context("setup", List.of(new FileMutation("Notes.txt", "edited")), List.of()),
                UUID.randomUUID(), Instant.now()).orElseThrow();
        var notes = setup.baseRevisions().get("Notes.txt").reference();
        assertThat(fixture.kernel().open("root", "Objective").currentVersion(notes.id())).contains(notes.version());
        files.writeFile("output/Ledger.txt", "quarantined");
        Files.delete(project.resolve("output/Notes.txt"));

        files.writeFile("mutations/after/Ledger.txt", "repaired");
        files.writeFile("mutations/after/Notes.txt", "again");
        var candidate = observer.inspect(context("after", List.of(new FileMutation("Ledger.txt", "repaired"),
                new FileMutation("Notes.txt", "again")), List.of()), UUID.randomUUID(), Instant.now()).orElseThrow();
        var state = fixture.kernel().open("root", "Objective");
        var ledger = candidate.baseRevisions().get("Ledger.txt").reference();
        assertThat(state.currentVersion(ledger.id())).contains(ledger.version());
        assertThat(candidate.baseRevisions()).doesNotContainKey("Notes.txt");
        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), candidate.id(), "after", Instant.now(),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "after"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = observer.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observer.writeObservation(report, evaluation);
        assertThat(new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(candidate, report))
                .isInstanceOf(SubmissionResult.Committed.class);

        long revision = fixture.kernel().open("root", "Objective").revision();
        observer.inspect(context("after", List.of(new FileMutation("Ledger.txt", "repaired")), List.of()),
                UUID.randomUUID(), Instant.now()).orElseThrow();
        assertThat(fixture.kernel().open("root", "Objective").revision()).isEqualTo(revision);

        // A publication whose record fails still leaves the journal following the live bytes.
        var merges = new LegacyMergeObserver(files, observer);
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalPublication",
                new LegacyJournalPublication(files, fixture.kernel()));
        files.writeFile("output/Ledger.txt", "written by a repair the merge did not verify");
        var staged = new LegacyMergeObserver.Staged(UUID.randomUUID(), candidate.project(), ActorId.random(), "after",
                java.util.Set.of("after"), java.util.Set.of("Ledger.txt"), candidate.baseRevisions(),
                java.util.Optional.of(candidate.changes()), Instant.now());
        merges.recordPublication("output", staged, null, Map.of(),
                Map.of("Ledger.txt", com.walpro.autobuilder.util.HashingUtils.hashSha256("repaired")));
        var followed = fixture.kernel().open("root", "Objective");
        assertThat(followed.currentVersion(ledger.id())).isPresent().get().isNotEqualTo(ledger.version());
        assertThat(followed.mutations().get(new MutationId(candidate.id())).status()).isEqualTo(MutationStatus.ACCEPTED);
    }

    private static com.walpro.autobuilder.core.lifecycle.CycleContextData context(
            String cycle, List<FileMutation> writes, List<String> deletions) {
        return com.walpro.autobuilder.core.lifecycle.CycleContextData.builder()
                .cycleName(cycle).currentGoalId("root").lastAttemptId(cycle).outputPath("output")
                .evolutionOutcome(new com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome(
                        writes, deletions, "", "")).build();
    }

    @Test
    void journalSelectionIgnoresMissingLegacyMetadataAndRetiresFailedSynthesis() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(fixture.candidate(), fixture.report());
        var reopened = legacyKernel(fixture.files());
        var projection = new LegacyJournalContributors(reopened);
        var roles = new com.walpro.autobuilder.core.build.FileRoleClassifier(
                new com.walpro.autobuilder.core.build.BuildToolProbeProperties());
        var snapshots = new com.walpro.autobuilder.core.persistence.MutationSnapshotService(fixture.files(),
                new ObjectMapper());
        var collector = new com.walpro.autobuilder.core.service.merge.FileVariantCollector(fixture.files(), snapshots, roles);
        org.springframework.test.util.ReflectionTestUtils.setField(collector, "requireJournalVerdicts", true);
        org.springframework.test.util.ReflectionTestUtils.setField(collector, "journalContributors", projection);
        var context = com.walpro.autobuilder.core.lifecycle.CycleContextData.builder()
                .cycleName("later-cycle").outputPath("output").build();
        assertThat(project.resolve("mutations/cycle/meta.json")).doesNotExist();
        assertThat(collector.hasAnyVariant(context)).isTrue();
        assertThat(collector.journalCandidates(context).get("cycle").writes()).containsEntry("Ledger.txt", "candidate");
        fixture.files().writeFile("output/Ledger.txt", "unrecorded edit");
        assertThat(collector.hasAnyVariant(context)).isFalse();
        fixture.files().writeFile("output/Ledger.txt", "baseline");

        var candidate = fixture.candidate();
        var staged = staged(candidate, "later-cycle");
        var baseline = Map.of("Ledger.txt", candidate.baseRevisions().get("Ledger.txt").content().digest().value());
        var merges = new LegacyMergeObserver(fixture.files(), new LegacyCandidateObserver(fixture.files()));
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalContributors", projection);
        merges.recordManifest(staged, baseline, Map.of(), Map.of("cycle", Map.of("Ledger.txt", "candidate")), Map.of());
        merges.rejectJournalCandidates("later-cycle", java.util.Set.of(new MutationId(candidate.id())));
        assertThat(collector.hasAnyVariant(context)).isFalse();
        assertThat(reopened.open("root", "Objective").mutations().get(new MutationId(candidate.id())).status())
                .isEqualTo(MutationStatus.REJECTED);
        assertThat(project.resolve("output/Ledger.txt")).hasContent("baseline");
    }

    @Test
    void selectsReadableCandidatesWhenAnotherAcceptedBlobIsCorruptOrMissing() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var acceptance = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot());
        assertThat(acceptance.record(fixture.candidate(), fixture.report())).isInstanceOf(SubmissionResult.Committed.class);

        var observations = new LegacyCandidateObserver(fixture.files());
        fixture.files().writeFile("mutations/separate/Entry.txt", "independent candidate");
        var separate = observations.inspect(context("separate", List.of(new FileMutation("Entry.txt", "independent candidate")),
                List.of()), UUID.randomUUID(), Instant.now()).orElseThrow();
        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), separate.id(), "separate", Instant.now(),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "separate"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        assertThat(acceptance.record(separate, report)).isInstanceOf(SubmissionResult.Committed.class);

        var projection = new LegacyJournalContributors(fixture.kernel());
        var output = project.resolve("output");
        var blob = project.resolve("meta/kernel/content").resolve(HashingUtils.hashSha256("candidate"));
        assertThat(projection.pending(output)).containsOnlyKeys("cycle", "separate");

        Files.writeString(blob, "corrupt");
        assertThat(projection.pending(output)).containsOnlyKeys("separate");
        Files.delete(blob);
        var remaining = projection.pending(output);
        assertThat(remaining).containsOnlyKeys("separate");
        assertThat(remaining.get("separate").writes()).containsEntry("Entry.txt", "independent candidate");
    }

    @Test
    void retiresAJournalCandidateAfterItsLastUnpublishedMergeAttempt() throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot()).record(fixture.candidate(), fixture.report());
        var id = new MutationId(fixture.candidate().id());
        var projection = new LegacyJournalContributors(legacyKernel(fixture.files()));
        var merges = new LegacyMergeObserver(fixture.files(), new LegacyCandidateObserver(fixture.files()));
        org.springframework.test.util.ReflectionTestUtils.setField(merges, "journalContributors", projection);
        var output = project.resolve("output");

        for (int attempt = 1; attempt < LegacyJournalContributors.MERGE_ATTEMPTS; attempt++) {
            merges.deferJournalCandidates("merge-" + attempt, java.util.Set.of(id), "build SKIPPED");
            assertThat(projection.pending(output)).containsKey("cycle");
        }
        merges.deferJournalCandidates("merge-last", java.util.Set.of(id), "build TIMEOUT");
        assertThat(projection.pending(output)).isEmpty();
        var state = legacyKernel(fixture.files()).open("root", "Objective");
        assertThat(state.mutations().get(id).status()).isEqualTo(MutationStatus.REJECTED);

        long revision = state.revision();
        merges.deferJournalCandidates("merge-after", java.util.Set.of(id), "nothing left to count");
        assertThat(legacyKernel(fixture.files()).open("root", "Objective").revision()).isEqualTo(revision);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "boot-gate,true,true", "boot-gate,false,true", "test-gate,true,true", "test-gate,false,true",
            "boot-gate,true,false", "test-gate,true,false"})
    void replaysDirectGateMeasurementsBeforeAccepting(String gate, boolean passes, boolean matches) throws Exception {
        var fixture = fixture("baseline", BuildResult.COMPILE_OK);
        var original = com.walpro.autobuilder.persistence.KernelPersistenceJson.createMapper()
                .readValue(fixture.report().toFile(), LegacyEvaluationObserver.Observation.class);
        var staged = Map.of("Ledger.txt",
                com.walpro.autobuilder.util.HashingUtils.hashSha256(matches ? "candidate" : "another candidate"));
        var boot = gate.equals("boot-gate") ? new LegacyEvaluationObserver.BootMeasurement(
                new com.walpro.autobuilder.core.build.PackageGate.PackageObservation(
                        BuildResult.COMPILE_OK, java.util.Optional.empty(), false),
                new com.walpro.autobuilder.core.build.BootGate.BootObservation(
                        true, passes ? List.of("ledger serves") : List.of(), List.of(), 1,
                        passes ? java.util.Optional.empty() : java.util.Optional.of(new com.walpro.autobuilder.goal.ClaimRefutation(
                                "the ledger does not answer", List.of("ledger serves")))),
                List.of("ledger serves", "a criterion no probe can ask")) : null;
        var suite = gate.equals("test-gate") ? new com.walpro.autobuilder.core.build.TestRunGate.CandidateSuite(
                original.build(), java.util.Optional.of(new com.walpro.autobuilder.core.build.TestRunReport(
                        1, 0, 0, passes ? 0 : 1, List.of(), Map.of())), java.util.Optional.empty(), java.util.Set.of(),
                staged) : null;
        var gateObservation = new LegacyEvaluationObserver.OriginatingGateObservation(
                gate, LegacyEvaluationObserver.GateStatus.PASSED, null, staged, boot, suite);
        var evaluation = new LegacyEvaluationObserver.Observation(original.id(), original.candidateId(), original.cycle(),
                original.observedAt(), original.build(), null, List.of(), MutationAcceptanceState.REJECTED, null,
                gateObservation);
        new LegacyCandidateObserver(fixture.files()).writeObservation(fixture.report(), evaluation);
        var result = new LegacyJournalAcceptance(fixture.kernel(), id -> activeRoot())
                .record(fixture.candidate(), fixture.report());
        if (passes && matches) assertThat(result).isInstanceOf(SubmissionResult.Committed.class);
        else assertDenied(result, RejectionCode.INSUFFICIENT_EVIDENCE);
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
        var kernel = legacyKernel(files);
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
                new BuildOutcome(result, "", 1, "compile", "cycle"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var report = directory.resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        return new Fixture(files, kernel, candidate, report);
    }

    private record Fixture(FileService files, LegacyProjectKernel kernel,
                           LegacyCandidateObserver.Observation candidate, Path report) {}
}
