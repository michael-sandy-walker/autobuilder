package com.walpro.autobuilder.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.controller.FileController;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeWorkspace;
import com.walpro.autobuilder.build.TestBuildToolRegistry;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.walpro.autobuilder.adapter.ProjectKernelFixture.legacyKernel;
import static com.walpro.autobuilder.persistence.ProjectKernelStorage.JOURNAL_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.walpro.autobuilder.run.build.VerifiedTree;
import com.walpro.autobuilder.testsupport.Run;
class KernelArtifactPublisherTest {
    @TempDir Path project;
    private final com.walpro.autobuilder.build.FileRoleClassifier roles = TestBuildToolRegistry.classifier();
    private FileService files;
    private ProjectKernel kernel;
    private Path live;

    @BeforeEach
    void startJournal() throws Exception {
        files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/a.txt", "original");
        files.writeFile("output/z.txt", "remove");
        live = project.resolve("output");
        kernel = legacyKernel(files, roles, KernelIdentity.identityOf(files));
        kernel.open("root", "Objective", java.util.List.of(new GoalEntity("root", "Objective", "system", GoalType.GOAL, null)));
    }

    @Test
    void publishesOnlyTheVerifiedInputsAndCommitsSeparateReadbackEvidence() throws Exception {
        var proof = proof();
        publisher(kernel).publishRepair(live, proof);

        assertThat(CompileProbeWorkspace.inputDigests(live, roles)).isEqualTo(proof.inputs());
        var view = kernel.view();
        assertThat(view.state().integrations().values()).singleElement().satisfies(integration -> {
            assertThat(integration.status()).isEqualTo(IntegrationStatus.VERIFIED);
            assertThat(integration.proposal().standaloneRepair()).isTrue();
            var receipt = integration.receipt().orElseThrow();
            assertThat(receipt.verifiedBy()).isNotEqualTo(receipt.receipt().executor());
            assertThat(integration.verification().orElseThrow().supportingEvidence())
                    .doesNotContainAnyElementsOf(integration.proposal().supportingEvidence());
        });
        assertThat(view.state().reservations()).isEmpty();
        assertThat(view.publishedRevisions().values()).extracting(revision -> revision.content().digest().value())
                .containsExactlyInAnyOrderElementsOf(proof.inputs().values());
    }

    @Test
    void namesThePublishedFilesAtEachCommittedRevision() throws Exception {
        var publisher = publisher(kernel);
        long before = publisher.committedRevision();
        var original = publisher.treeInputs(live);
        publisher.publishRepair(live, proof());
        long after = publisher.committedRevision();

        assertThat(after).isGreaterThan(before);
        assertThat(publisher.publishedInputsAt(before)).as("T4-KO: the files as they were at the earlier revision")
                .isEqualTo(original);
        assertThat(publisher.publishedInputsAt(after)).isEqualTo(publisher.treeInputs(live));
        assertThatThrownBy(() -> publisher.publishedInputsAt(after + 1))
                .hasMessageContaining("no committed revision " + (after + 1));
    }

    @Test
    void restoresAnEarlierRevisionAsANewFencedPublicationAndFencesOffLaterCandidates() throws Exception {
        var publisher = publisher(kernel);
        long point = publisher.committedRevision();
        Path copy = project.resolve("checkpoint-copy");
        Files.createDirectories(copy);
        Files.writeString(copy.resolve("a.txt"), "original");
        Files.writeString(copy.resolve("z.txt"), "remove");
        var later = proof();
        publisher.publishRepair(live, later);
        int integrations = kernel.view().state().integrations().size();

        publisher.publishRestore(live, copy, point);

        assertThat(Files.readString(live.resolve("a.txt"))).isEqualTo("original");
        assertThat(live.resolve("z.txt")).exists();
        assertThat(live.resolve("b.txt")).doesNotExist();
        assertThat(publisher.treeInputs(live)).isEqualTo(publisher.publishedInputsAt(point));
        assertThat(kernel.view().state().integrations()).as("history kept: a new publication, verified")
                .hasSize(integrations + 1)
                .allSatisfy((id, integration) -> assertThat(integration.status()).isEqualTo(IntegrationStatus.VERIFIED));
        assertThat(publisher.publishedInputsAt(publisher.committedRevision())).isEqualTo(publisher.treeInputs(live));

        long restored = publisher.committedRevision();
        publisher.publishRestore(live, copy, point);
        assertThat(publisher.committedRevision()).as("already there: nothing published").isEqualTo(restored);

        // A candidate verified against the superseded tree cannot land on the restored one.
        var stale = new VerifiedTree("lineage-resume", later.build(), later.inputs(),
                Map.of("a.txt", HashingUtils.hashSha256("again"), "b.txt", HashingUtils.hashSha256("added")),
                Map.of("a.txt", "again"), Set.of());
        assertThatThrownBy(() -> publisher.publishRepair(live, stale)).isInstanceOf(IOException.class);
        assertThat(Files.readString(live.resolve("a.txt"))).isEqualTo("original");
    }

    @Test
    void refusesToRestoreFilesTheJournalNeverPublishedAtThatRevision() throws Exception {
        var publisher = publisher(kernel);
        long point = publisher.committedRevision();
        Path copy = project.resolve("checkpoint-copy");
        Files.createDirectories(copy);
        Files.writeString(copy.resolve("a.txt"), "something else");
        publisher.publishRepair(live, proof());

        assertThatThrownBy(() -> publisher.publishRestore(live, copy, point))
                .hasMessageContaining("not the ones the journal published at revision " + point);
        assertThat(Files.readString(live.resolve("a.txt"))).isEqualTo("edited");
    }

    @Test
    void rejectsUnaccountedChangesAndLiveDriftBeforeReservation() throws Exception {
        var proof = proof();
        var wrongUpdates = new VerifiedTree(proof.gate(), proof.build(), proof.baseline(),
                proof.inputs(), Map.of("a.txt", "edited"), proof.deletions());
        assertThatThrownBy(() -> publisher(kernel).publishRepair(live, wrongUpdates))
                .isInstanceOf(IOException.class).hasMessageContaining("unaccounted change");

        files.writeFile("output/outside.txt", "operator edit");
        assertThatThrownBy(() -> publisher(kernel).publishRepair(live, proof))
                .isInstanceOf(IOException.class).hasMessageContaining("live artifact tree differs");
        assertThat(live.resolve("a.txt")).hasContent("original");
        assertThat(kernel.view().state().integrations()).isEmpty();
    }

    @Test
    void directFileEndpointsCannotChangeThePublishedTree() throws Exception {
        var controller = new FileController(files);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "kernelPublisher", publisher(kernel));
        Files.createSymbolicLink(project.resolve("alias"), live);

        assertThatThrownBy(() -> controller.write("output/a.txt", "unverified"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> controller.delete("alias/a.txt"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("409");
        assertThatThrownBy(() -> controller.uploadFile(new org.springframework.mock.web.MockMultipartFile(
                "file", "a.txt", "text/plain", new byte[]{1}), "alias/subdirectory/new.txt"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("409");
        controller.write("meta/operator-note.txt", "allowed");

        assertThat(live.resolve("a.txt")).hasContent("original");
        assertThat(live.resolve("subdirectory")).doesNotExist();
        assertThat(project.resolve("meta/operator-note.txt")).hasContent("allowed");
    }

    @Test
    void reopensAnInterruptedReservationAndRestoresOnlyItsRecordedBaseline() throws Exception {
        var proof = proof();
        var oldRevisions = kernel.view().publishedRevisions();
        publisher(kernel).publishRepair(live, proof);
        keepJournalThrough("IntegrationStarted");
        Files.writeString(live.resolve("a.txt"), "original");
        Files.delete(live.resolve("b.txt"));
        Files.writeString(live.resolve("z.txt"), "remove");

        // The worker writes the first reserved artifact and exits without unwinding the publisher.
        var executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var worker = new ProcessBuilder(executable, "-cp", classpath, InterruptedWriter.class.getName(), project.toString())
                .redirectErrorStream(true).redirectOutput(project.resolve("worker.log").toFile()).start();
        try {
            assertThat(worker.waitFor(20, TimeUnit.SECONDS)).isTrue();
            assertThat(worker.exitValue()).withFailMessage("Worker output: %s", Files.readString(project.resolve("worker.log")))
                    .isEqualTo(86);
        } finally {
            if (worker.isAlive()) worker.destroyForcibly();
        }
        assertThat(live.resolve("a.txt")).hasContent("edited");
        assertThat(live.resolve("b.txt")).doesNotExist();
        assertThat(live.resolve("z.txt")).hasContent("remove");

        var reopened = reopen();
        var reserved = reopened.view().state().integrations().values().iterator().next();
        assertThat(reserved.status()).isEqualTo(IntegrationStatus.IN_PROGRESS);
        assertThat(publisher(reopened).hasUnverifiedPublication()).isTrue();
        assertThat(reopened.view().state().reservations()).hasSize(3);
        var oldRequest = request(reserved, oldRevisions);
        publisher(reopened).recover();

        assertThat(CompileProbeWorkspace.inputDigests(live, roles)).isEqualTo(proof.baseline());
        assertThat(reopened.view().state().integrations().get(reserved.id()).status()).isEqualTo(IntegrationStatus.ABORTED);
        assertThat(reopened.view().state().reservations()).isEmpty();
        assertThatThrownBy(() -> new FencedTreePublisher(live, new FileEventJournal(project.resolve(JOURNAL_PATH)),
                KernelSnapshot.empty(), reopened.contentStore(), Clock.systemUTC()).publish(oldRequest))
                .isInstanceOf(IOException.class).hasMessageContaining("does not permit");
    }

    @Test
    void theRunsCycleBoundaryRollsBackAnInterruptedReservationBeforeTheContextIsRead() throws Exception {
        var proof = proof();
        publisher(kernel).publishRepair(live, proof);
        keepJournalThrough("IntegrationStarted");
        // The worker wrote the first reserved artifact before it stopped; the others are as they were.
        Files.writeString(live.resolve("a.txt"), "edited");
        Files.delete(live.resolve("b.txt"));
        Files.writeString(live.resolve("z.txt"), "remove");

        var reopened = reopen();
        var goals = org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalFixture.class);
        var contexts = org.mockito.Mockito.mock(com.walpro.autobuilder.core.lifecycle.CycleContextCoordinator.class);
        var treeWhenRead = new java.util.ArrayList<Map<String, String>>();
        org.mockito.Mockito.when(contexts.prepareRuntimeContext(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            treeWhenRead.add(CompileProbeWorkspace.inputDigests(live, roles));
            return java.util.Optional.empty();
        });
        var service = com.walpro.autobuilder.testsupport.AutobuilderServiceBuilder.service()
                .with(com.walpro.autobuilder.core.lifecycle.SeedCoordinator.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.lifecycle.SeedCoordinator.class))
                .with(com.walpro.autobuilder.core.bootstrap.BuildSystemBootstrap.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.bootstrap.BuildSystemBootstrap.class))
                .with(com.walpro.autobuilder.platform.FileService.class, files)
                .with(com.walpro.autobuilder.settings.AutobuilderConfigProperties.class, org.mockito.Mockito.mock(com.walpro.autobuilder.settings.AutobuilderConfigProperties.class))
                .with(com.walpro.autobuilder.core.init.SystemResetConfig.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.init.SystemResetConfig.class))
                .with(com.walpro.autobuilder.core.lifecycle.CycleContextCoordinator.class, contexts)
                .with(com.walpro.autobuilder.core.lifecycle.CycleExecutor.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.lifecycle.CycleExecutor.class))
                .with(com.walpro.autobuilder.core.persistence.CyclePersistenceService.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.persistence.CyclePersistenceService.class))
                .with(com.walpro.autobuilder.core.service.CycleLoggingService.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.service.CycleLoggingService.class))
                .with(com.walpro.autobuilder.goal.GoalFixture.class, goals)
                .with(com.walpro.autobuilder.client.LlmCircuitBreaker.class, org.mockito.Mockito.mock(com.walpro.autobuilder.client.LlmCircuitBreaker.class))
                .with(com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.class, org.mockito.Mockito.mock(com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.class))
                .with(com.walpro.autobuilder.goal.GoalConsolidationService.class, org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalConsolidationService.class))
                .with(com.walpro.autobuilder.platform.RunIdentityService.class, org.mockito.Mockito.mock(com.walpro.autobuilder.platform.RunIdentityService.class))
                .with(KernelArtifactPublisher.class, publisher(reopened))
                .build();

        Run.of(service).requestedCycle();

        assertThat(treeWhenRead).containsExactly(proof.baseline());
        assertThat(reopen().view().state().integrations().values()).extracting(Integration::status)
                .containsExactly(IntegrationStatus.ABORTED);
        assertThat(reopen().view().state().reservations()).isEmpty();
        org.mockito.Mockito.verify(com.walpro.autobuilder.testsupport.TreeSync.of(goals)).recoverJournalGoals();
    }

    @Test
    void restartVerifiesACommittedWriteWithoutRevertingIt() throws Exception {
        var proof = proof();
        publisher(kernel).publishRepair(live, proof);
        keepJournalThrough("IntegrationCompleted");

        var reopened = reopen();
        assertThat(reopened.view().state().integrations().values()).extracting(Integration::status)
                .containsExactly(IntegrationStatus.APPLIED);
        assertThat(publisher(reopened).hasUnverifiedPublication()).isTrue();
        publisher(reopened).recover();
        assertThat(reopened.view().state().integrations().values()).extracting(Integration::status)
                .containsExactly(IntegrationStatus.VERIFIED);
        assertThat(publisher(reopened).hasUnverifiedPublication()).isFalse();
        assertThat(CompileProbeWorkspace.inputDigests(live, roles)).isEqualTo(proof.inputs());
    }

    private ProjectKernel reopen() {
        return legacyKernel(files, roles, KernelIdentity.identityOf(files));
    }

    private void keepJournalThrough(String eventType) throws IOException {
        var journal = kernel.journal();
        var events = journal.parse(journal.readBytes());
        var last = events.stream().filter(event -> event.eventType().equals(eventType)).findFirst().orElseThrow();
        Files.write(project.resolve(JOURNAL_PATH), KernelPersistenceJson.createMapper()
                .writeValueAsBytes(events.subList(0, Math.toIntExact(last.sequence()))));
    }

    private static FencedTreePublisher.WriteRequest request(Integration integration, Map<ArtifactId, ArtifactRevision> revisions) {
        var baselines = new HashMap<ArtifactId, ArtifactRevision>();
        var tokens = new HashMap<ArtifactId, Long>();
        for (var reservation : integration.reservations()) {
            tokens.put(reservation.artifactId(), reservation.fencingToken());
            if (reservation.expectedBaseVersion().isPresent()) {
                baselines.put(reservation.artifactId(), revisions.get(reservation.artifactId()));
            }
        }
        return new FencedTreePublisher.WriteRequest(integration.id(),
                integration.reservations().getFirst().reservedFor(), tokens, baselines);
    }

    public static final class InterruptedWriter {
        public static void main(String[] args) throws Exception {
            var root = Path.of(args[0]);
            var files = new FileService(root.toString(), new ObjectMapper());
            var project = legacyKernel(files);
            var view = project.view();
            var integration = view.state().integrations().values().iterator().next();
            var store = project.contentStore();
            ArtifactStore stopAtSecondWrite = new ArtifactStore() {
                public ContentReference store(InputStream content, String mediaType) {
                    return store.store(content, mediaType);
                }

                public InputStream retrieve(ContentReference reference) {
                    if (reference.digest().value().equals(HashingUtils.hashSha256("added"))) Runtime.getRuntime().halt(86);
                    return store.retrieve(reference);
                }

                public boolean exists(ContentReference reference) {
                    return store.exists(reference);
                }
            };
            new FencedTreePublisher(root.resolve("output"), project.journal(),
                    KernelSnapshot.empty(), stopAtSecondWrite, Clock.systemUTC())
                    .publish(request(integration, view.publishedRevisions()));
        }
    }

    private KernelArtifactPublisher publisher(ProjectKernel projectKernel) {
        return new KernelArtifactPublisher(projectKernel, files, roles, new JournalContributors(projectKernel));
    }

    private VerifiedTree proof() throws IOException {
        return new VerifiedTree("lineage-resume",
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle"),
                CompileProbeWorkspace.inputDigests(live, roles),
                Map.of("a.txt", HashingUtils.hashSha256("edited"), "b.txt", HashingUtils.hashSha256("added")),
                Map.of("a.txt", "edited", "b.txt", "added"), Set.of("z.txt"));
    }
}
