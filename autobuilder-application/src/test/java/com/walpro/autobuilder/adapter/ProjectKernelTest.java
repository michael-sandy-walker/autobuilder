package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.goal.GoalEntities;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.integration.*;
import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.integration.IntegrationFailed;
import com.walpro.autobuilder.kernel.event.integration.IntegrationStarted;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.model.GoalProgressState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.walpro.autobuilder.adapter.ProjectKernelFixture.legacyKernel;
import static com.walpro.autobuilder.persistence.ProjectKernelStorage.JOURNAL_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectKernelTest {
    @TempDir Path project;

    @Test
    void reopensTheOriginalProjectAndReplaysLaterEvents() throws Exception {
        var path = project.resolve(JOURNAL_PATH);
        var firstRun = newKernel().open("legacy-root", "Keep a balanced ledger");
        var projectId = KernelIdentity.projectId(KernelIdentity.identityOf(new FileService(project.toString(), new ObjectMapper())));
        var rootId = new GoalId(KernelIdentity.scopedId(projectId, "goal", "legacy-root"));
        assertThat(firstRun.revision()).isEqualTo(1);
        assertThat(firstRun.findGoal(rootId).orElseThrow().specification().objective())
                .isEqualTo("Keep a balanced ledger");

        var journal = new FileEventJournal(path);
        var bootstrap = journal.readAfter(0, 1).getFirst();
        assertThat(bootstrap.payload()).isInstanceOfSatisfying(ProjectBootstrapped.class, event -> {
            assertThat(event.projectId()).isEqualTo(projectId);
            assertThat(event.legacyRootGoalId()).isEqualTo("legacy-root");
        });

        var next = new Goal(new GoalId(UUID.randomUUID()), Optional.of(rootId),
                new GoalSpecification("Subgoal", "Record an entry", Set.of(), List.of()),
                List.of(), List.of(), GoalStatus.ACTIVE);
        var command = UUID.randomUUID();
        journal.appendAtomically(command, 1, List.of(new EventEnvelope(EventId.random(), command, projectId,
                Optional.empty(), 2, 1, "GoalCreated", bootstrap.actor(), Instant.now(), new GoalCreated(next))));

        var reopened = newKernel().open("new-legacy-root", "A later specification");
        assertThat(reopened.revision()).isEqualTo(2);
        assertThat(reopened.goals()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of(rootId, firstRun.findGoal(rootId).orElseThrow(), next.id(), next));
        assertThat(new FileEventJournal(path).readAfter(0, 10)).hasSize(2);
    }

    @Test
    void concurrentOpenersCommitOneBootstrap() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> {
                start.await();
                return newKernel().open("root", "Objective");
            });
            var b = workers.submit(() -> {
                start.await();
                return newKernel().open("root", "Objective");
            });
            start.countDown();
            assertThat(a.get()).isEqualTo(b.get());
        }
        assertThat(new FileEventJournal(project.resolve(JOURNAL_PATH)).readAfter(0, 10)).hasSize(1);
    }

    @Test
    void rejectsAJournalCopiedFromADifferentProject() throws Exception {
        newKernel().open("root", "Objective");
        var other = Files.createTempDirectory(project, "other-");
        var copiedJournal = other.resolve(JOURNAL_PATH);
        Files.createDirectories(copiedJournal.getParent());
        Files.copy(project.resolve(JOURNAL_PATH), copiedJournal);
        var otherKernel = legacyKernel(new FileService(other.toString(), new ObjectMapper()));
        assertThatThrownBy(() -> otherKernel.open("root", "Objective"))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("does not belong");
    }

    @Test
    void openingAnotherProjectLeavesTheFirstProjectsJournalAndContentIntact(@TempDir Path other) throws Exception {
        var goals = List.of(new GoalEntity("root", "Keep a balanced ledger", "planner", GoalType.GOAL, null));
        var filesA = new FileService(project.toString(), new ObjectMapper());
        filesA.writeFile("output/Ledger.txt", "project a");
        var kernelA = legacyKernel(filesA);
        var originalA = kernelA.open("root", "Keep a balanced ledger", goals);
        var journalA = kernelA.journal();
        byte[] journalBytesA = journalA.readBytes();
        var importA = (LegacyStateImported) journalA.readAfter(1, 1).getFirst().payload();
        var ledgerA = importA.baseline().get("Ledger.txt").content();

        var filesB = new FileService(other.toString(), new ObjectMapper());
        filesB.writeFile("output/Ledger.txt", "project b");
        var kernelB = legacyKernel(filesB);
        kernelB.open("root", "Keep a balanced ledger", goals);
        var journalB = kernelB.journal();
        assertThat(journalB.readAfter(0, 1).getFirst().payload())
                .isInstanceOfSatisfying(ProjectBootstrapped.class, event -> {
                    assertThat(event.projectId()).isEqualTo(kernelB.projectId());
                    assertThat(event.projectId()).isNotEqualTo(kernelA.projectId());
                });
        var importB = (LegacyStateImported) journalB.readAfter(1, 1).getFirst().payload();
        var ledgerB = importB.baseline().get("Ledger.txt").content();

        var reopenedA = legacyKernel(new FileService(project.toString(), new ObjectMapper()));
        assertThat(reopenedA.open("root", "Keep a balanced ledger", goals)).isEqualTo(originalA);
        assertThat(reopenedA.projectId()).isEqualTo(kernelA.projectId());
        assertThat(reopenedA.journal().readBytes()).isEqualTo(journalBytesA);
        var contentA = new FileContentStore(project.resolve("meta/kernel/content"));
        var contentB = new FileContentStore(other.resolve("meta/kernel/content"));
        assertThat(contentA.exists(ledgerA)).isTrue();
        assertThat(contentA.exists(ledgerB)).isFalse();
        assertThat(contentB.exists(ledgerB)).isTrue();
        assertThat(contentB.exists(ledgerA)).isFalse();
    }

    @Test
    void importsObservedStateAndRecoversAReservedWriteFromTheProjectJournal() throws Exception {
        var root = new GoalEntity("root", "Keep a balanced ledger", "planner", GoalType.GOAL, null);
        var child = new GoalEntity("child", "Record an entry", "planner", GoalType.SUBGOAL, "root");
        var output = Files.createDirectory(project.resolve("output"));
        var liveFile = Files.writeString(output.resolve("Ledger.txt"), "baseline");
        var files = new FileService(project.toString(), new ObjectMapper());
        var observations = new CandidateRecords(files);
        var observationPath = observations.storageDirectory();
        var legacyStore = new FileContentStore(observationPath.resolve("content"));
        var capture = new CandidateManifestCapture(legacyStore);
        var actor = ActorId.random();
        var at = Instant.EPOCH.plusSeconds(5);
        var projectId = KernelIdentity.projectId(KernelIdentity.identityOf(new FileService(project.toString(), new ObjectMapper())));
        var baseline = capture.captureBaseline(projectId, "Ledger.txt", Files.readAllBytes(liveFile), actor, at);
        var changes = capture.capture(projectId, Map.of("Ledger.txt", baseline),
                Map.of("Ledger.txt", "candidate".getBytes(java.nio.charset.StandardCharsets.UTF_8)), actor, at).orElseThrow();
        var candidate = new CandidateRecords.Observation(UUID.randomUUID(), projectId, "child", "cycle-1",
                at, Map.of("Ledger.txt", baseline), changes, null);
        observations.writeObservation(observationPath.resolve(candidate.id() + ".json"), candidate);
        var evaluation = new EvaluationRecorder.Observation(UUID.randomUUID(), candidate.id(), "cycle-1", at,
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-1"), null, List.of(),
                MutationAcceptanceState.ACCEPTED, null, null);
        observations.writeObservation(observationPath.resolve("evaluation-" + evaluation.id() + ".json"), evaluation);

        files.writeFile("mutations/cycle-unwitnessed/meta.json", """
                {"currentSubGoalId":"child","lastAttemptId":"unwitnessed","mutationState":"ACCEPTED"}
                """);
        var imported = newKernel().open("root", root.getDescription(), List.of(root, child));
        var mutationId = new MutationId(candidate.id());
        var evidenceId = new EvidenceId(evaluation.id());
        var artifact = baseline.reference().id();
        var rootId = new GoalId(KernelIdentity.scopedId(projectId, "goal", "root"));
        var childId = new GoalId(KernelIdentity.scopedId(projectId, "goal", "child"));
        assertThat(imported.revision()).isEqualTo(2);
        assertThat(imported.hasIncompleteRequiredSubGoals(rootId)).isTrue();
        assertThat(imported.mutations().get(mutationId).status()).isEqualTo(MutationStatus.PROPOSED);
        var proposal = imported.mutations().get(mutationId).proposal();
        assertThat(proposal.goalId()).isEqualTo(childId);
        assertThat(imported.attempts()).containsKey(proposal.attemptId());
        assertThat(imported.evidence()).containsKeys(evidenceId,
                new EvidenceId(KernelIdentity.scopedId(projectId, "mutation-snapshot", "cycle-unwitnessed")));
        assertThat(imported.attempts()).containsKey(new com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId(
                KernelIdentity.scopedId(projectId, "attempt", "unwitnessed")));
        assertThat(imported.mutations()).containsOnlyKeys(mutationId);
        assertThat(imported.currentVersion(artifact)).contains(baseline.reference().version());

        var path = project.resolve(JOURNAL_PATH);
        var journal = new FileEventJournal(path);
        var integrationId = IntegrationId.random();
        var reservation = new ArtifactReservation(artifact, integrationId, Optional.of(baseline.reference().version()),
                actor, 4, at.plusSeconds(120));
        var integration = new Integration(new IntegrationProposal(integrationId, Set.of(mutationId), changes, Set.of(evidenceId)),
                IntegrationStatus.IN_PROGRESS, List.of(reservation), Map.of(), Optional.empty(), Optional.empty());
        append(journal, 3, actor, at, new MutationAccepted(mutationId,
                new MutationAcceptance(actor, Set.of(evidenceId), Set.of(), "Fixture acceptance", at)));
        append(journal, 4, actor, at, new IntegrationStarted(integration));

        var pending = newKernel().open("root", root.getDescription(), List.of(root, child));
        assertThat(pending.revision()).isEqualTo(4);
        assertThat(pending.hasPendingIntegrations(childId)).isTrue();
        assertThat(pending.reservations()).containsEntry(artifact, reservation);
        var goalDefinitions = goalCommands(newKernel());
        goalDefinitions.define(List.of(root, child));
        assertThat(goalDefinitions.close("child", "ready", (criteria, input) -> true))
                .hasValueSatisfying(reason -> assertThat(reason).contains("PENDING_INTEGRATIONS"));
        long afterGoalRefusal = newKernel().view().state().revision();

        // Simulate interruption after the worker wrote the candidate but before it recorded completion.
        Files.writeString(liveFile, "candidate");
        append(journal, afterGoalRefusal + 1, actor, at, new IntegrationFailed(new IntegrationFailure(integrationId,
                "interrupted", "Worker stopped during publication", Set.of(artifact), Optional.empty(), true, at)));
        var restarted = newKernel().open("root", root.getDescription(), List.of(root, child));
        assertThat(restarted.integrations().get(integrationId).status()).isEqualTo(IntegrationStatus.RECOVERY_REQUIRED);
        assertThat(restarted.reservations()).containsEntry(artifact, reservation);
        var importedEvent = (com.walpro.autobuilder.kernel.event.LegacyStateImported)
                new FileEventJournal(path).readAfter(1, 1).getFirst().payload();
        var persistedBaseline = Map.of(artifact, importedEvent.baseline().get("Ledger.txt"));
        var content = new FileContentStore(path.getParent().resolve("content"));
        var publisher = new FencedTreePublisher(output, new FileEventJournal(path), KernelSnapshot.empty(), content,
                Clock.fixed(at.plusSeconds(1), ZoneOffset.UTC));
        var stale = new FencedTreePublisher.WriteRequest(integrationId, actor, Map.of(artifact, 3L), persistedBaseline);
        assertThatThrownBy(() -> publisher.restoreBaseline(stale)).isInstanceOf(java.io.IOException.class);
        assertThat(liveFile).hasContent("candidate");
        var request = new FencedTreePublisher.WriteRequest(integrationId, actor, Map.of(artifact, 4L), persistedBaseline);
        var receipt = publisher.restoreBaseline(request);
        publisher.corroborate(request, receipt, true);
        assertThat(liveFile).hasContent("baseline");
        var proof = new VerifiedExecutionReceipt(receipt, ActorId.random(), imported.attempts().get(proposal.attemptId()).capability(), at.plusSeconds(2));
        append(journal, afterGoalRefusal + 2, actor, at, new com.walpro.autobuilder.kernel.event.integration.IntegrationRecovered(proof));
        var recovered = newKernel().open("root", root.getDescription(), List.of(root, child));
        assertThat(recovered.revision()).isEqualTo(afterGoalRefusal + 2);
        assertThat(recovered.integrations().get(integrationId).status()).isEqualTo(IntegrationStatus.ABORTED);
        assertThat(recovered.reservations()).isEmpty();
        assertThat(recovered.currentVersion(artifact)).contains(baseline.reference().version());
        assertThatThrownBy(() -> publisher.restoreBaseline(request)).isInstanceOf(java.io.IOException.class);
        assertThat(goalDefinitions.close("child", "ready after recovery", (criteria, input) -> true)).isEmpty();
    }

    private static void append(FileEventJournal journal, long sequence, ActorId actor, Instant at, DomainEvent event) {
        var command = UUID.randomUUID();
        journal.appendAtomically(command, sequence - 1, List.of(new EventEnvelope(EventId.random(), command, command,
                Optional.empty(), sequence, 1, event.getClass().getSimpleName(), actor, at, event)));
    }

    @Test
    void aMovedProjectKeepsItsJournalAndAResetStartsANewOne(@TempDir Path elsewhere) throws Exception {
        newKernel().open("legacy-root", "Keep a balanced ledger");
        var moved = elsewhere.resolve("moved");
        org.springframework.util.FileSystemUtils.copyRecursively(project, moved);

        var reopened = legacyKernel(new FileService(moved.toString(), new ObjectMapper()))
                .open("legacy-root", "Keep a balanced ledger");
        assertThat(reopened.revision()).isEqualTo(1);

        Files.delete(moved.resolve("meta/run-identity.json"));
        assertThatThrownBy(() -> legacyKernel(new FileService(moved.toString(), new ObjectMapper()))
                .open("legacy-root", "Keep a balanced ledger"))
                .hasMessageContaining("does not belong to this project");
    }

    @Test
    void liveGoalFulfillmentRequiresAnAffirmativeCheckOfThePublishedInputs() throws Exception {
        var root = new GoalEntity("root", "Keep a balanced ledger", "system", GoalType.GOAL, null);
        root.setMetadata(new java.util.HashMap<>(Map.of("acceptanceCriteria", List.of("Checks the balance"))));
        var output = Files.createDirectories(project.resolve("output"));
        var liveFile = Files.writeString(output.resolve("Ledger.txt"), "published");
        var kernel = newKernel();
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var journal = goalCommands(kernel);
        journal.define(List.of(root));
        assertThat(journal.close("root", "abstained", (criteria, input) -> false)).isPresent();
        assertThatThrownBy(() -> journal.close("root", "drift", (criteria, input) -> {
            try {
                Files.writeString(liveFile, "drifted");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return true;
        })).hasMessageContaining("does not match");
        Files.writeString(liveFile, "published");
        assertThat(journal.close("root", "observed", (criteria, input) -> {
            assertThat(criteria).containsExactly("Checks the balance");
            assertThat(input).containsExactlyEntriesOf(Map.of("Ledger.txt", "published"));
            return true;
        })).isEmpty();
        assertThat(newKernel().view().state().goals().values()).singleElement().satisfies(goal ->
                assertThat(goal.status()).isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED));
    }

    @Test
    void planningDefinitionsAreJournaledInParentOrderAndKeepCurrentVersionsOnRepeat() throws Exception {
        var root = new GoalEntity("root", "Keep a balanced ledger", "system", GoalType.GOAL, null);
        var child = new GoalEntity("checks", "Add tests", "planner", GoalType.SUBGOAL, "root");
        child.setMetadata(new java.util.HashMap<>(Map.of("acceptanceCriteria", List.of("Checks the balance"))));
        var kernel = newKernel();
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var definitions = goalCommands(kernel);
        definitions.define(List.of(child, root));

        var snapshot = kernel.view().state();
        var childGoal = snapshot.goals().values().stream()
                .filter(goal -> goal.specification().objective().equals("Add tests")).findFirst().orElseThrow();
        assertThat(childGoal.completionCriteria()).singleElement().satisfies(
                criterion -> assertThat(criterion.description()).isEqualTo("Checks the balance"));
        assertThat(snapshot.goalRelationships()).anyMatch(relationship -> relationship.target().equals(childGoal.id())
                && relationship.type() == com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.REQUIRED_SUBGOAL);
        definitions.define(List.of(root, child));
        assertThat(kernel.view().state().revision()).isEqualTo(snapshot.revision());
    }

    @Test
    void plannerGraduatesReopensAndFulfillsGoalsThroughTheJournalAndRecoversItsViews() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var definitions = goalCommands(kernel);
        var planner = planner(files, definitions);
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("child", "Record all ledger entries", false, "root");
        Commands.of(planner).setAcceptanceCriteria("child", List.of("Records a debit", "Records a credit"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());

        assertThat(com.walpro.autobuilder.testsupport.Progression.of(planner).graduateSubgoal("child", List.of(2), List.of("Records a debit", "Records a credit"))).isPresent();
        var followUp = planner.getAllGoals().stream().filter(goal -> goal.getId().startsWith("micro-"))
                .findFirst().orElseThrow().getId();
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED);
        Progression.of(planner).applyGoalProgress("root", GoalProgressState.FULFILLED, "too early");
        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);

        Progression.of(planner).applyGoalProgress(followUp, GoalProgressState.FULFILLED, "credit observed");
        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(planner.getRootGoal().getResolution()).contains("closure ledger clear");

        // Simulate a missing GoalStack and a new process with no legacy view.
        Files.delete(project.resolve("meta/GoalStack.json"));
        var replayed = planner(files, goalCommands(newKernel()));
        com.walpro.autobuilder.testsupport.TreeSync.of(replayed).recoverJournalGoals();
        assertThat(replayed.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED);
        assertThat(replayed.getGoalById(followUp).getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(replayed.getRootGoal().getResolution()).isEqualTo(planner.getRootGoal().getResolution());
        assertThat(project.resolve("meta/GoalStack.json")).exists();

        assertThat(Commands.of(replayed).reactivateGoal(followUp)).containsExactly(followUp, "root");
        new com.walpro.autobuilder.goal.ResumeRegrounding(com.walpro.autobuilder.testsupport.Tree.of(replayed), com.walpro.autobuilder.testsupport.Commands.of(replayed)).reground("resumed");
        var transitions = kernel.journal().readAfter(0, 1000).stream().map(EventEnvelope::payload)
                .filter(GoalDispositionRecorded.class::isInstance).map(GoalDispositionRecorded.class::cast).toList();
        assertThat(transitions).extracting(GoalDispositionRecorded::kind).containsExactly(
                GoalDispositionRecorded.Kind.GRADUATED, GoalDispositionRecorded.Kind.REOPENED,
                GoalDispositionRecorded.Kind.REOPENED, GoalDispositionRecorded.Kind.REGROUNDED);
        assertThat(kernel.view().state().assessments()).isEmpty();
    }

    @Test
    void plannerStatusChangesAreTheJournalsSoARestartRecoversThemUnchanged() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        Commands.of(planner).addSubGoal("report", "Report the balance", false, "root");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());

        Progression.of(planner).transitionGoal("parser", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, "stuck on the format");
        Progression.of(planner).transitionGoal("report", com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED, "covered by the parser work");

        Files.delete(project.resolve("meta/GoalStack.json"));
        var replayed = planner(files, goalCommands(newKernel()));
        com.walpro.autobuilder.testsupport.TreeSync.of(replayed).recoverJournalGoals();
        for (var id : List.of("parser", "report")) {
            var live = planner.getGoalById(id);
            var recovered = replayed.getGoalById(id);
            assertThat(recovered.getStatus()).as(id).isEqualTo(live.getStatus());
            assertThat(recovered.getGivenUp()).as(id).isNotNull().isEqualTo(live.getGivenUp());
            assertThat(recovered.getResolution()).as(id).isEqualTo(live.getResolution());
        }
        assertThat(planner.getGoalById("parser").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP);
        assertThat(planner.getGoalById("report").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED);
    }

    @Test
    void aRestoreBringsTheJournalsGoalsBackToTheirStatusAtThePointAndRetiresLaterOnes() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        Commands.of(planner).addSubGoal("report", "Report the balance", false, "root");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        long point = kernel.committedRevision();

        Progression.of(planner).transitionGoal("parser", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, "stuck on the format");
        Commands.of(planner).addSubGoal("export", "Export the ledger", false, "root");
        Progression.of(planner).transitionGoal("export", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, "no exporter");
        assertThat(kernel.committedRevision()).isGreaterThan(point);

        com.walpro.autobuilder.testsupport.TreeSync.of(planner).restoreGoalStateAt(point, "cycle-1", Map.of(), Set.of("root", "parser", "report"), "parser", "root");

        var goals = kernel.view().state().goals();
        var sources = kernel.view().goalSources();
        java.util.function.Function<String, com.walpro.autobuilder.kernel.domain.goal.GoalStatus> status = source ->
                goals.get(sources.entrySet().stream().filter(e -> e.getValue().equals(source)).findFirst().orElseThrow().getKey()).status();
        assertThat(status.apply("parser")).as("given up after the point: open again")
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE);
        assertThat(status.apply("export")).as("created after the point, failed since: rewound out, not blocking")
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED);
        assertThat(status.apply("report")).isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE);
        assertThat(planner.getGoalById("parser").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(planner.getGoalById("export").getStatus()).as("the planner takes the journal's word")
                .isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED);
        assertThat(planner.getGoalById("export").getResolution()).contains("rewound out by the restore to cycle-1");
        assertThat(planner.getCurrentSubGoalId()).isEqualTo("parser");

        // History stays: the journal only grew, and a restart reads the restored statuses back.
        assertThat(kernel.journal().readAfter(0, 1000).stream().map(EventEnvelope::payload)
                .filter(GoalDispositionRecorded.class::isInstance).count()).isGreaterThanOrEqualTo(4);
        Files.delete(project.resolve("meta/GoalStack.json"));
        var replayed = planner(files, goalCommands(newKernel()));
        com.walpro.autobuilder.testsupport.TreeSync.of(replayed).recoverJournalGoals();
        assertThat(replayed.getGoalById("parser").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);

        // Run again -- as when an interrupted restore is finished -- it changes nothing more.
        long after = kernel.committedRevision();
        assertThat(goalCommands(kernel).restoreStatusesTo(point, "cycle-1")).isZero();
        assertThat(kernel.committedRevision()).isEqualTo(after);
    }

    /**
     * T4-MR, authority audit row B: a goal closed only in the planner's own record ({@code GoalStack.json}, edited
     * behind the journal's back) is open again after a restart -- the journal, which never fulfilled it, wins, and
     * the planner's record is rewritten to match.
     */
    @Test
    void aGoalClosedOnlyInGoalStackIsOpenAgainAfterARestart() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());

        var stack = project.resolve("meta/GoalStack.json");
        var mapper = new ObjectMapper();
        var tree = mapper.readTree(stack.toFile());
        assertThat(markCompleted(tree, "parser")).as("the record holds the goal").isTrue();
        mapper.writeValue(stack.toFile(), tree);

        var restarted = planner(files, goalCommands(newKernel()));
        assertThat(restarted.getGoalById("parser").getStatus()).as("the edited record, before recovery")
                .isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).recoverJournalGoals();

        assertThat(restarted.getGoalById("parser").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(kernelStatus("parser")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(fulfillmentsOf(newKernel(), "parser")).isZero();
        assertThat(mapper.readTree(stack.toFile()).toString()).doesNotContain("\"COMPLETED\"");
    }

    private static boolean markCompleted(com.fasterxml.jackson.databind.JsonNode node, String id) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            if (id.equals(object.path("id").asText(null))) {
                object.put("status", "COMPLETED");
                return true;
            }
        }
        for (var child : node) if (markCompleted(child, id)) return true;
        return false;
    }

    @Test
    void aViewBehindTheJournalTakesTheJournalsDefinitionsAndIsNeverWrittenBackIntoIt() throws Exception {
        // T4-MJ: the journal is the source of the goals it holds. A GoalStack saved before a definition change stands
        // in for a projection the change never reached (an interrupted write). The boundary used to publish the
        // planner's definitions first, which wrote that stale view back over the committed change.
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        Commands.of(planner).setAcceptanceCriteria("parser", List.of("Entries are parsed"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        var staleView = Files.readString(project.resolve("meta/GoalStack.json"));

        Commands.of(planner).updateDescription("parser", "Parse ledger entries and their dates");
        Commands.of(planner).setAcceptanceCriteria("parser", List.of("Entries are parsed", "Dates are parsed"));
        Files.writeString(project.resolve("meta/GoalStack.json"), staleView);

        var commands = goalCommands(newKernel());
        var restarted = planner(files, commands);
        assertThat(restarted.getGoalById("parser").getDescription()).isEqualTo("Parse ledger entries");
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).importGoalsTheJournalLacks();
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).recoverJournalGoals();

        var parser = restarted.getGoalById("parser");
        assertThat(parser.getDescription()).isEqualTo("Parse ledger entries and their dates");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(parser).get("acceptanceCriteria")).isEqualTo(List.of("Entries are parsed", "Dates are parsed"));
        var committed = commands.committedGoal("parser", restarted.getAllGoals()).orElseThrow();
        assertThat(committed.description()).isEqualTo("Parse ledger entries and their dates");
        assertThat(committed.criteria()).containsExactly("Entries are parsed", "Dates are parsed");
        assertThat(Files.readString(project.resolve("meta/GoalStack.json"))).contains("Dates are parsed");
    }

    @Test
    void aGoalsPlanningIsTheJournalsAndARestartedViewTakesItBack() throws Exception {
        // T4-MJ: a work item's gate, set directly on the goal, reaches the journal through the planner's metadata
        // save, before the views; a view that missed it gets it back from the journal.
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        var staleView = Files.readString(project.resolve("meta/GoalStack.json"));

        Commands.of(planner).updateWorkItem("parser", item -> item.withOriginatingGate("boot-gate"));
        com.walpro.autobuilder.testsupport.Commands.of(planner).setPlanRationale("root", "parse before reporting");
        Files.writeString(project.resolve("meta/GoalStack.json"), staleView);

        var commands = goalCommands(newKernel());
        var committed = commands.committedGoal("parser", planner.getAllGoals()).orElseThrow().planning();
        assertThat(committed.workItem().originatingGate()).isEqualTo("boot-gate");
        assertThat(commands.committedGoal("root", planner.getAllGoals()).orElseThrow().planning().rationale())
                .isEqualTo("parse before reporting");

        var restarted = planner(files, commands);
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(restarted.getGoalById("parser")))
                .doesNotContainKey(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE);
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).importGoalsTheJournalLacks();
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).recoverJournalGoals();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(restarted.getGoalById("parser")))
                .extractingByKey(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE).isEqualTo("boot-gate");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(restarted.getGoalById("root")))
                .extractingByKey("planRationale").isEqualTo("parse before reporting");
    }

    @Test
    void aJournalWrittenBeforeGoalsHadPlanningTakesTheViewsPlanningOnce() throws Exception {
        // T4-MJ: a goal the journal recorded under envelope schema 1 has no planning there; its view's planning is
        // imported once, after which the journal is its source like any other part of the definition.
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        var journalFile = project.resolve("meta/kernel/project-events.json");
        var schemaOne = Files.readString(journalFile).replaceAll("\"schemaVersion\"\\s*:\\s*3", "\"schemaVersion\" : 1")
                .replaceAll(",\\s*\"planning\"\\s*:\\s*\\{[^{}]*(\\{[^{}]*\\}[^{}]*)*\\}", "");
        Files.writeString(journalFile, schemaOne);
        assertThat(schemaOne).contains("\"schemaVersion\" : 1").doesNotContain("\"schemaVersion\" : 3")
                .doesNotContain("\"planning\"");

        var commands = goalCommands(newKernel());
        assertThat(commands.committedGoal("parser", planner.getAllGoals()).orElseThrow().planning())
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE);
        var restarted = planner(files, commands);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(GoalEntities.goal(restarted, "parser"), "inputId", "input-1");
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).importGoalsTheJournalLacks();
        assertThat(commands.committedGoal("parser", restarted.getAllGoals()).orElseThrow().planning().inputId())
                .isEqualTo("input-1");
    }

    @Test
    void aGoalOnlyTheViewHoldsIsImportedIntoTheJournalOnce() throws Exception {
        // T4-MJ: an older project's goals reach the journal the first time it opens; after that, nothing is written
        // into the journal from the view.
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        var commands = goalCommands(newKernel());
        var restarted = planner(files, commands);
        var legacy = new GoalEntity("legacy-report", "Report the balance", "planner", GoalType.SUBGOAL, "root");
        GoalEntities.root(restarted).getSubGoals().add(legacy);
        @SuppressWarnings("unchecked")
        var map = com.walpro.autobuilder.testsupport.PlannerTree.goals(restarted);
        map.put(legacy.getId(), legacy);

        assertThat(commands.committedGoal("legacy-report", restarted.getAllGoals())).isEmpty();
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).importGoalsTheJournalLacks();
        assertThat(commands.committedGoal("legacy-report", restarted.getAllGoals())).isPresent();
        long events = Files.size(project.resolve("meta/kernel/project-events.json"));
        com.walpro.autobuilder.testsupport.TreeSync.of(restarted).importGoalsTheJournalLacks();
        assertThat(Files.size(project.resolve("meta/kernel/project-events.json"))).isEqualTo(events);
    }

    @Test
    void aRevisedPlanReopensItsFulfilledGoalWhenTheDefinitionsArePublished() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("child", "Record ledger entries", false, "root");
        Commands.of(planner).addSubGoal("later", "Report the balance", false, "root");
        Commands.of(planner).setAcceptanceCriteria("child", List.of("Records a debit"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        Progression.of(planner).applyGoalProgress("child", GoalProgressState.FULFILLED, "debit observed");
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);

        Commands.of(planner).setAcceptanceCriteria("child", List.of("Records a debit", "Records a credit"));
        Commands.of(planner).publishGoalDefinitions();
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).recoverJournalGoals();

        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(newKernel().view().state().goals().values()).filteredOn(goal ->
                        goal.specification().objective().equals("Record ledger entries")).singleElement()
                .satisfies(goal -> assertThat(goal.completionCriteria()).hasSize(2));
    }

    @Test
    void aDuplicateProposalIsSkippedAndAdoptedSubgoalsReachTheJournalInTheProposedOrder() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        var graph = mock(GoalGraphService.class);
        when(graph.findAllDescriptions(org.mockito.ArgumentMatchers.anyInt())).thenAnswer(call ->
                planner.getAllGoals().stream().map(GoalView::getDescription).toList());
        var adoption = new com.walpro.autobuilder.goal.SubgoalAdoption(com.walpro.autobuilder.testsupport.Tree.of(planner), com.walpro.autobuilder.testsupport.Commands.of(planner),
                new com.walpro.autobuilder.goal.GoalSimilarityService(graph));
        var criteria = Map.of(
                "Record every debit entry in the ledger", List.of("A debit is stored"),
                "Record every credit entry in the ledger", List.of("A credit is stored"),
                "Report the running balance after each entry", List.of("The balance is shown"));

        var first = adoption.adopt(new com.walpro.autobuilder.goal.SubgoalAdoption.Proposal(null,
                List.of("Record every debit entry in the ledger", "Record every credit entry in the ledger"),
                criteria, Map.of(), "debits before credits"), List.of(), false, "cycle-1");
        var second = adoption.adopt(new com.walpro.autobuilder.goal.SubgoalAdoption.Proposal(null,
                List.of("Record every debit entry in the ledger", "Report the running balance after each entry"),
                criteria, Map.of(), null), List.of(), false, "cycle-2");

        assertThat(first.adopted()).isEqualTo(2);
        assertThat(second.skipped()).containsExactly("Record every debit entry in the ledger");
        var adopted = new java.util.ArrayList<>(first.adoptedIds());
        adopted.addAll(second.adoptedIds());
        assertThat(planner.getSubGoals("root")).extracting(GoalView::getId).containsExactlyElementsOf(adopted);
        // Admitted by the adoption itself: a fresh process reads them from the journal before any cycle boundary.
        var journaled = newKernel().view();
        assertThat(journaled.goalSources().values()).containsSubsequence(adopted);
        for (var id : adopted) {
            var goal = journaled.state().goals().get(new com.walpro.autobuilder.kernel.domain.goal.GoalId(
                    KernelIdentity.scopedId(journaled.projectId(), "goal", id)));
            assertThat(goal.completionCriteria()).hasSize(1);
        }
    }

    @Test
    void aRevisedGoalClosesOnlyOnCurrentEvidenceAndOnlyOnceThroughTheNormalCompletionCall() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        var holds = new java.util.HashSet<>(List.of("Records a debit"));
        var verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap())).thenAnswer(call -> {
            List<String> asked = call.getArgument(2);
            var unconfirmed = asked.stream().filter(criterion -> !holds.contains(criterion)).toList();
            return unconfirmed.isEmpty() ? CriteriaVerificationService.CompletionVerification.allClear()
                    : CriteriaVerificationService.CompletionVerification.blocked("not observed", unconfirmed);
        });
        planner.setCriteriaVerificationService(verifier);
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("child", "Record ledger entries", true, "root");
        Commands.of(planner).addSubGoal("later", "Report the balance", false, "root");
        Commands.of(planner).setAcceptanceCriteria("child", List.of("Records a debit"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        Progression.of(planner).applyGoalProgress("child", GoalProgressState.FULFILLED, "debit observed");
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);

        // The plan revises the goal; the cycle boundary publishes it and the journal reopens it.
        Commands.of(planner).setAcceptanceCriteria("child", List.of("Records a debit", "Records a credit"));
        Commands.of(planner).publishGoalDefinitions();
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).recoverJournalGoals();
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);

        // The debit evidence from before the revision does not close it.
        Progression.of(planner).applyGoalProgress("child", GoalProgressState.FULFILLED, "debit still observed");
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        org.mockito.Mockito.verify(verifier).verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(),
                org.mockito.ArgumentMatchers.eq(List.of("Records a debit", "Records a credit")), anyMap());

        holds.add("Records a credit");
        Progression.of(planner).applyGoalProgress("child", GoalProgressState.FULFILLED, "credit observed");
        Progression.of(planner).applyGoalProgress("child", GoalProgressState.FULFILLED, "credit observed again");
        assertThat(planner.getGoalById("child").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);

        var view = newKernel().view();
        var child = new com.walpro.autobuilder.kernel.domain.goal.GoalId(
                KernelIdentity.scopedId(view.projectId(), "goal", "child"));
        var fulfillments = kernel.journal().readAfter(0, 1000).stream().map(EventEnvelope::payload)
                .filter(com.walpro.autobuilder.kernel.event.goal.GoalFulfilled.class::isInstance)
                .map(com.walpro.autobuilder.kernel.event.goal.GoalFulfilled.class::cast)
                .filter(fulfilled -> fulfilled.fulfillment().goalId().equals(child)).toList();
        assertThat(fulfillments).hasSize(2);
        assertThat(fulfillments.getLast().fulfillment().satisfiedCriteria()).hasSize(2);
        assertThat(view.state().goals().get(child).status())
                .isEqualTo(com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED);
    }

    /**
     * T1-HN: a boot-gate item without criteria is judged on its objective, the defect it was raised for. Run
     * 2026-12-07_22-58-07: the boot gate saw the application serve, the model could not confirm the defect's wording
     * from the files, and the fixed item stayed open. A clean serving re-observation closes it; an abstained one leaves
     * the model's check deciding.
     */
    @Test
    void aBootGateItemWithoutCriteriaClosesOnACleanServingObservationNotOnItsWording() throws Exception {
        String defect = "the application runs, but spec-named endpoint(s) fail at runtime: GET /books answers 404";
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/App.txt", "published");
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        var verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.blocked("not confirmed", List.of(defect)));
        planner.setCriteriaVerificationService(verifier);
        boolean[] servesCleanly = {false};
        @SuppressWarnings("unchecked")
        java.util.Map<String, String>[] lookedOn = new java.util.Map[]{publishedInputs(files)};
        planner.setClosureClaimVerifier(new com.walpro.autobuilder.build.ClosureClaimVerifier() {
            @Override
            public java.util.Optional<com.walpro.autobuilder.run.goal.ClaimRefutation> refute(String goalId,
                                                                                         List<String> criteria, String spec) {
                return java.util.Optional.empty();
            }

            @Override
            public DefectRecheck recheckObservedDefect(String goalId, String observed, String spec) {
                return new DefectRecheck(java.util.Optional.empty(), servesCleanly[0], lookedOn[0]);
            }
        });
        Commands.of(planner).resetInitialGoal("root", "Serve the library");
        Commands.of(planner).addSubGoal("gate", defect, true, "root");
        Commands.of(planner).addSubGoal("later", "Report the loans", false, "root");
        Commands.of(planner).updateWorkItem("gate", item -> item.withOriginatingGate(com.walpro.autobuilder.run.build.BlockerTypes.GATE_BOOT)
                .withClaim(com.walpro.autobuilder.run.build.BlockerTypes.CLAIM_SERVES));
        kernel.open("root", "Serve the library", planner.getAllGoals());

        // The launch abstained: nothing was seen, so the model's check of the wording decides, and it refuses.
        Progression.of(planner).applyGoalProgress("gate", GoalProgressState.FULFILLED, "score-based closure");
        assertThat(planner.getGoalById("gate").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);

        // T4-MG: a clean look made on other inputs than the published ones is no evidence for them.
        servesCleanly[0] = true;
        lookedOn[0] = java.util.Map.of("App.txt", "a digest of something else");
        Progression.of(planner).applyGoalProgress("gate", GoalProgressState.FULFILLED, "score-based closure");
        assertThat(planner.getGoalById("gate").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);

        // The application was seen to serve cleanly on the published inputs: that observation closes the item.
        lookedOn[0] = publishedInputs(files);
        Progression.of(planner).applyGoalProgress("gate", GoalProgressState.FULFILLED, "score-based closure");
        assertThat(planner.getGoalById("gate").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(kernelStatus("gate")).isEqualTo(GoalStatus.FULFILLED);
        org.mockito.Mockito.verify(verifier, org.mockito.Mockito.times(2))
                .verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap());
    }

    private static java.util.Map<String, String> publishedInputs(FileService files) {
        try {
            return com.walpro.autobuilder.build.CompileProbeWorkspace.inputDigests(files.resolveSecurePath("output"),
                    new com.walpro.autobuilder.build.FileRoleClassifier(
                            new com.walpro.autobuilder.build.BuildToolProbeProperties()));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void aGoalAnyCreatorAddsIsInTheJournalAsSoonAsItIsCreated() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());

        // The shape a gate uses for a repair item: added at the root and made current, outside any planning wave.
        Commands.of(planner).addSubGoal("gate-item", "Fix the compile error in Ledger.java", true);

        assertThat(newKernel().view().goalSources().values()).contains("gate-item");
    }

    @Test
    void aGoalTheJournalRefusesIsNotCreated() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        var definitions = mock(com.walpro.autobuilder.goal.GoalLifecycleCommands.class);
        org.mockito.Mockito.doThrow(new java.io.IOException("refused")).when(definitions)
                .define(org.mockito.ArgumentMatchers.any());
        var planner = planner(files, definitions);
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");

        assertThatThrownBy(() -> Commands.of(planner).addSubGoal("refused", "Fix the compile error in Ledger.java", true))
                .hasMessageContaining("refused");
        assertThat(planner.getGoalById("refused")).isNull();
        assertThat(planner.getCurrentSubGoalId()).isNotEqualTo("refused");
        assertThat(Files.readString(project.resolve("meta/GoalStack.json"))).doesNotContain("\"refused\"");
    }

    @Test
    void aRescopedGoalIsDelegatedToItsResidueInTheJournal() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        var kernel = newKernel();
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("loans", "Implement the loans endpoint", true, "root");
        Commands.of(planner).setAcceptanceCriteria("loans", List.of("POST /loans answers 201", "an unknown book answers 404"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());

        var residue = com.walpro.autobuilder.testsupport.Progression.of(planner).rescopeResidueSubGoal("loans", List.of("an unknown book answers 404")).orElseThrow();

        assertThat(planner.getGoalById("loans").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED);
        var view = newKernel().view();
        var loans = com.walpro.autobuilder.goal.GoalEntityMapping.goalId(view.projectId(), "loans");
        var follow = com.walpro.autobuilder.goal.GoalEntityMapping.goalId(view.projectId(), residue);
        var delegated = kernel.journal().readAfter(0, 1000).stream().map(EventEnvelope::payload)
                .filter(GoalDispositionRecorded.class::isInstance).map(GoalDispositionRecorded.class::cast)
                .filter(disposition -> disposition.goalId().equals(loans)).toList();
        assertThat(delegated).singleElement().satisfies(disposition -> {
            assertThat(disposition.kind()).isEqualTo(GoalDispositionRecorded.Kind.DELEGATED);
            assertThat(disposition.followUp()).containsExactly(follow);
        });
        assertThat(view.state().goalRelationships()).contains(new com.walpro.autobuilder.kernel.domain.goal.GoalRelationship(
                loans, follow, com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.REFINES));
    }

    @Test
    void theRootClosesThroughTheNormalCompletionCallWhenItsLastChildCloses() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = ledgerWithTwoChildren(files, kernel);

        Progression.of(planner).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debit observed");
        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.ACTIVE);

        Progression.of(planner).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credit observed");

        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(planner.getRootGoal().getResolution()).contains("closure ledger clear");
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);
        assertThat(fulfillmentsOf(kernel, "root")).isEqualTo(1);
    }

    @Test
    void aChangedSpecificationReopensTheClosedRootWhenItIsMade() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = ledgerWithTwoChildren(files, kernel);
        Progression.of(planner).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debit observed");
        Progression.of(planner).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credit observed");
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);

        // The operator rewords the root in the goal explorer; no cycle boundary follows.
        assertThat(Commands.of(planner).updateDescription("root", "Keep a balanced ledger in two currencies")).isTrue();

        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(newKernel().view().state().goals().get(kernelId("root")).specification().objective())
                .isEqualTo("Keep a balanced ledger in two currencies");
    }

    @Test
    void aCriteriaEditReachesTheJournalWhenItIsMadeAndReopensTheFinishedGoalAndItsRoot() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = ledgerWithTwoChildren(files, kernel);
        Progression.of(planner).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debit observed");
        Progression.of(planner).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credit observed");
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);

        Commands.of(planner).setAcceptanceCriteria("debits", List.of("Records a debit", "Refuses a negative debit"));

        assertThat(newKernel().view().state().goals().get(kernelId("debits")).completionCriteria())
                .extracting(c -> c.description()).containsExactly("Records a debit", "Refuses a negative debit");
        assertThat(kernelStatus("debits")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(planner.getGoalById("debits").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(planner.getGoalById("credits").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
    }

    @Test
    void aCriteriaEditTheJournalRefusesIsUndone() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        var definitions = mock(com.walpro.autobuilder.goal.GoalLifecycleCommands.class);
        var planner = planner(files, definitions);
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("debits", "Record debits", true, "root");
        Commands.of(planner).setAcceptanceCriteria("debits", List.of("Records a debit"));
        org.mockito.Mockito.doThrow(new java.io.IOException("refused")).when(definitions)
                .define(org.mockito.ArgumentMatchers.any());

        assertThatThrownBy(() -> Commands.of(planner).setAcceptanceCriteria("debits", List.of("Records a credit")))
                .hasMessageContaining("refused the changed definition");
        assertThatThrownBy(() -> Commands.of(planner).updateDescription("debits", "Record credits"))
                .hasMessageContaining("refused the changed definition");

        var debits = planner.getGoalById("debits");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(debits).get("acceptanceCriteria")).isEqualTo(List.of("Records a debit"));
        assertThat(debits.getDescription()).isEqualTo("Record debits");
        assertThat(Files.readString(project.resolve("meta/GoalStack.json"))).doesNotContain("Records a credit");
    }

    @Test
    void projectInputReopensTheClosedRootAndItsWorkClosesItAgain() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = ledgerWithTwoChildren(files, kernel);
        Progression.of(planner).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debit observed");
        Progression.of(planner).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credit observed");
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);

        var landed = com.walpro.autobuilder.testsupport.Commands.of(planner).landIntent("input-1", "Export the ledger as CSV", List.of("Writes ledger.csv"));

        assertThat(planner.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(kernelStatus(landed)).isEqualTo(GoalStatus.ACTIVE);
        assertThat(dispositionsOf(kernel, "root")).containsExactly(GoalDispositionRecorded.Kind.REOPENED);

        Progression.of(planner).applyGoalProgress(landed, GoalProgressState.FULFILLED, "csv written");
        assertThat(kernelStatus(landed)).isEqualTo(GoalStatus.FULFILLED);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);
        assertThat(fulfillmentsOf(kernel, "root")).isEqualTo(2);

        // Decided work reopens it the same way.
        var decided = com.walpro.autobuilder.testsupport.Commands.of(planner).addDecidedWork("Reject a negative amount", "input-2");
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.ACTIVE);
        assertThat(kernelStatus(decided)).isEqualTo(GoalStatus.ACTIVE);
        assertThat(dispositionsOf(kernel, "root")).containsExactly(
                GoalDispositionRecorded.Kind.REOPENED, GoalDispositionRecorded.Kind.REOPENED);
    }

    @Test
    void aResumedLineageRecoversTheJournalsStatusesRegroundsActiveWorkAndClosesFromThere() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "published");
        var kernel = newKernel();
        var planner = ledgerWithTwoChildren(files, kernel);
        Progression.of(planner).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debit observed");
        Commands.of(planner).saveCriteriaPassStatus("credits", Map.of(1, true));
        planner.saveCriteriaFailStreak("credits", Map.of(1, 3));

        // A new process: the resume of a kernel lineage in ProjectLifecycle.performStart.
        var resumed = planner(files, goalCommands(newKernel()));
        Commands.of(resumed).publishGoalDefinitions();
        com.walpro.autobuilder.testsupport.TreeSync.of(resumed).recoverJournalGoals();
        new com.walpro.autobuilder.goal.ResumeRegrounding(com.walpro.autobuilder.testsupport.Tree.of(resumed), com.walpro.autobuilder.testsupport.Commands.of(resumed)).reground("Resumed kernel lineage");

        assertThat(resumed.getGoalById("debits").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(resumed.getGoalById("credits").getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        assertThat(resumed.getCriteriaPassStatus(resumed.getGoalById("credits"))).isEmpty();
        assertThat(resumed.getCriteriaFailStreak(resumed.getGoalById("credits"))).isEmpty();
        assertThat(dispositionsOf(kernel, "credits")).containsExactly(GoalDispositionRecorded.Kind.REGROUNDED);
        assertThat(dispositionsOf(kernel, "debits")).isEmpty();

        Progression.of(resumed).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credit observed");
        assertThat(resumed.getRootGoal().getStatus()).isEqualTo(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);
        assertThat(kernelStatus("root")).isEqualTo(GoalStatus.FULFILLED);
        assertThat(fulfillmentsOf(kernel, "debits")).isEqualTo(1);
    }

    /** A root with two children, each with one criterion, the first current, and the journal opened on them. */
    private GoalFixture ledgerWithTwoChildren(FileService files, ProjectKernel kernel) throws Exception {
        var planner = planner(files, goalCommands(kernel));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("debits", "Record debits", true, "root");
        Commands.of(planner).addSubGoal("credits", "Record credits", false, "root");
        Commands.of(planner).setAcceptanceCriteria("debits", List.of("Records a debit"));
        Commands.of(planner).setAcceptanceCriteria("credits", List.of("Records a credit"));
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        return planner;
    }

    private GoalId kernelId(String plannerId) throws Exception {
        return com.walpro.autobuilder.goal.GoalEntityMapping.goalId(newKernel().view().projectId(), plannerId);
    }

    /** The goal's status as a fresh replay of the journal has it. */
    private GoalStatus kernelStatus(String plannerId) throws Exception {
        return newKernel().view().state().goals().get(kernelId(plannerId)).status();
    }

    private long fulfillmentsOf(ProjectKernel kernel, String plannerId) throws Exception {
        var id = kernelId(plannerId);
        return kernel.journal().readAfter(0, 10_000).stream().map(EventEnvelope::payload)
                .filter(com.walpro.autobuilder.kernel.event.goal.GoalFulfilled.class::isInstance)
                .map(com.walpro.autobuilder.kernel.event.goal.GoalFulfilled.class::cast)
                .filter(fulfilled -> fulfilled.fulfillment().goalId().equals(id)).count();
    }

    private List<GoalDispositionRecorded.Kind> dispositionsOf(ProjectKernel kernel, String plannerId) throws Exception {
        var id = kernelId(plannerId);
        return kernel.journal().readAfter(0, 10_000).stream().map(EventEnvelope::payload)
                .filter(GoalDispositionRecorded.class::isInstance).map(GoalDispositionRecorded.class::cast)
                .filter(disposition -> disposition.goalId().equals(id)).map(GoalDispositionRecorded::kind).toList();
    }

    private static com.walpro.autobuilder.goal.GoalLifecycleCommands goalCommands(ProjectKernel kernel) {
        return new com.walpro.autobuilder.goal.GoalLifecycleCommands(new KernelProjectJournal(kernel));
    }

    private GoalFixture planner(FileService files, com.walpro.autobuilder.goal.GoalLifecycleCommands definitions) throws Exception {
        var planner = new GoalFixture(files, mock(GoalGraphService.class), new GoalPlannerConfigProperties(), definitions);
        var verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        planner.setCriteriaVerificationService(verifier);
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).load();
        return planner;
    }

    private com.walpro.autobuilder.platform.RunIdentityService identity;

    /** Kernels opened in one application share its single lineage service, as the Spring bean does. */
    private synchronized ProjectKernel newKernel() {
        var files = new FileService(project.toString(), new ObjectMapper());
        if (identity == null) identity = KernelIdentity.identityOf(files);
        return legacyKernel(files, new com.walpro.autobuilder.build.FileRoleClassifier(
                new com.walpro.autobuilder.build.BuildToolProbeProperties()), identity);
    }

    @Test
    void sharesOneReplayUntilTheJournalChanges(@TempDir Path root) throws Exception {
        var files = new FileService(root.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var kernel = legacyKernel(files);
        kernel.open("root", "Objective", java.util.List.of(new GoalEntity("root", "Objective", "system", GoalType.GOAL, null)));

        var first = kernel.view();
        assertThat(kernel.view()).isSameAs(first);
        assertThat(first.publishedRevisions()).hasSize(1);
        assertThatThrownBy(() -> first.of(java.util.UUID.randomUUID())).hasMessageContaining("another lineage");

        var roles = new com.walpro.autobuilder.build.FileRoleClassifier(new com.walpro.autobuilder.build.BuildToolProbeProperties());
        new KernelArtifactPublisher(kernel, files, roles, new JournalContributors(kernel))
                .publishImport(files.resolveSecurePath("output"), java.util.Map.of("Ledger.txt", "rewritten"), java.util.Set.of());
        var after = kernel.view();
        assertThat(after).isNotSameAs(first);
        assertThat(after.state().revision()).isGreaterThan(first.state().revision());
    }
}
