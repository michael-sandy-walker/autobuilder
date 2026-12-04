package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.TestBuildToolRegistry;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalType;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.event.integration.IntegrationStarted;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KernelArtifactPublisherTest {
    @TempDir Path project;
    private final com.walpro.autobuilder.core.build.FileRoleClassifier roles = TestBuildToolRegistry.classifier();
    private FileService files;
    private LegacyProjectKernel kernel;
    private Path live;

    @BeforeEach
    void startJournal() throws Exception {
        files = new FileService(project.toString(), new ObjectMapper());
        files.writeFile("output/a.txt", "original");
        files.writeFile("output/z.txt", "remove");
        live = project.resolve("output");
        kernel = new LegacyProjectKernel(files, roles, LegacyKernelIdentity.identityOf(files));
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
    void rejectsUnaccountedChangesAndLiveDriftBeforeReservation() throws Exception {
        var proof = proof();
        var wrongUpdates = new KernelArtifactPublisher.VerifiedTree(proof.gate(), proof.build(), proof.baseline(),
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
    void reopensAnInterruptedReservationAndRestoresOnlyItsRecordedBaseline() throws Exception {
        var proof = proof();
        var oldRevisions = kernel.view().publishedRevisions();
        publisher(kernel).publishRepair(live, proof);
        // Recreate the durable journal cut and filesystem image of a worker killed after its first write.
        var journal = kernel.journal();
        var events = journal.parse(journal.readBytes());
        var start = events.stream().filter(event -> event.payload() instanceof IntegrationStarted).findFirst().orElseThrow();
        Files.write(project.resolve(LegacyProjectKernel.JOURNAL_PATH), KernelPersistenceJson.createMapper()
                .writeValueAsBytes(events.subList(0, Math.toIntExact(start.sequence()))));
        Files.delete(live.resolve("b.txt"));
        Files.writeString(live.resolve("z.txt"), "remove");

        var reopened = new LegacyProjectKernel(files, roles, LegacyKernelIdentity.identityOf(files));
        var reserved = reopened.view().state().integrations().values().iterator().next();
        assertThat(reserved.status()).isEqualTo(IntegrationStatus.IN_PROGRESS);
        assertThat(reopened.view().state().reservations()).hasSize(3);
        var base = new HashMap<com.walpro.autobuilder.kernel.domain.artifact.ArtifactId, ArtifactRevision>();
        var tokens = new HashMap<com.walpro.autobuilder.kernel.domain.artifact.ArtifactId, Long>();
        for (var reservation : reserved.reservations()) {
            tokens.put(reservation.artifactId(), reservation.fencingToken());
            if (reservation.expectedBaseVersion().isPresent()) {
                base.put(reservation.artifactId(), oldRevisions.get(reservation.artifactId()));
            }
        }
        var oldRequest = new FencedTreePublisher.WriteRequest(reserved.id(),
                reserved.reservations().getFirst().reservedFor(), tokens, base);
        publisher(reopened).recover();

        assertThat(CompileProbeWorkspace.inputDigests(live, roles)).isEqualTo(proof.baseline());
        assertThat(reopened.view().state().integrations().get(reserved.id()).status()).isEqualTo(IntegrationStatus.ABORTED);
        assertThat(reopened.view().state().reservations()).isEmpty();
        assertThatThrownBy(() -> new FencedTreePublisher(live, new FileEventJournal(project.resolve(LegacyProjectKernel.JOURNAL_PATH)),
                KernelSnapshot.empty(), reopened.contentStore(), Clock.systemUTC()).publish(oldRequest))
                .isInstanceOf(IOException.class).hasMessageContaining("does not permit");
    }

    private KernelArtifactPublisher publisher(LegacyProjectKernel projectKernel) {
        return new KernelArtifactPublisher(projectKernel, files, roles, new LegacyJournalContributors(projectKernel));
    }

    private KernelArtifactPublisher.VerifiedTree proof() throws IOException {
        return new KernelArtifactPublisher.VerifiedTree("lineage-resume",
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle"),
                CompileProbeWorkspace.inputDigests(live, roles),
                Map.of("a.txt", HashingUtils.hashSha256("edited"), "b.txt", HashingUtils.hashSha256("added")),
                Map.of("a.txt", "edited", "b.txt", "added"), Set.of("z.txt"));
    }
}
