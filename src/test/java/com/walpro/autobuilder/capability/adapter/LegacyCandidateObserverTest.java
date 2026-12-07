package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.persistence.FileContentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class LegacyCandidateObserverTest {
    @TempDir
    Path project;

    @BeforeEach
    void createTrees() throws Exception {
        Files.createDirectories(project.resolve("output"));
        Files.createDirectories(project.resolve("mutations/cycle-1"));
    }

    @Test
    void readsPublishedBytesAndVerifiesStagedWritesBeforeRecordingTheProposal() throws Exception {
        write("output/edit.txt", "before\r\n");
        write("output/remove.txt", "removed");
        write("mutations/cycle-1/edit.txt", "after\n");
        write("mutations/cycle-1/add.txt", "new");
        var observer = observer();
        var context = context(
                List.of(new FileMutation("edit.txt", "after\n"), new FileMutation("add.txt", "new")),
                List.of("remove.txt", "already-absent.txt")
        );

        var id = RecordedCandidates.record(observer, context).orElseThrow();
        var observation = observer().load(id).orElseThrow();
        assertThat(observation.legacyGoal()).isEqualTo("subgoal");
        assertThat(observation.legacyAttempt()).isEqualTo("attempt-1");
        assertThat(observation.changes().changes()).hasExactlyElementsOfTypes(
                ArtifactCreation.class, ArtifactModification.class, ArtifactDeletion.class
        );
        var edit = (ArtifactModification) observation.changes().changes().get(1);
        assertThat(Files.readString(project.resolve("output/edit.txt"))).isEqualTo("before\r\n");
        assertThat(Files.exists(project.resolve("output/remove.txt"))).isTrue();

        var baseline = observation.baseRevisions().get("edit.txt");
        assertThat(baseline.reference()).isEqualTo(edit.base());
        var content = new FileContentStore(project.resolve("meta/kernel-shadow/content"));
        try (var stream = content.retrieve(baseline.content())) {
            assertThat(stream.readAllBytes()).containsExactly("before\r\n".getBytes(UTF_8));
        }
        try (var stream = content.retrieve(edit.candidate().content())) {
            assertThat(stream.readAllBytes()).containsExactly("after\n".getBytes(UTF_8));
        }
    }

    @Test
    void omitsIncompleteOrUnchangedProposals() throws Exception {
        write("output/edit.txt", "same");
        write("mutations/cycle-1/edit.txt", "same");
        var observer = observer();

        assertThat(RecordedCandidates.record(observer, context(List.of(new FileMutation("edit.txt", "different")), List.of())))
                .isEmpty();
        assertThat(RecordedCandidates.record(observer, context(List.of(new FileMutation("edit.txt", "same")), List.of())))
                .isEmpty();
        assertThat(RecordedCandidates.record(observer, context(List.of(new FileMutation("../escape.txt", "x")), List.of())))
                .isEmpty();
    }

    private LegacyCandidateObserver observer() {
        return new LegacyCandidateObserver(new FileService(project.toString(), new ObjectMapper()));
    }

    private void write(String path, String content) throws Exception {
        Files.writeString(project.resolve(path), content);
    }

    private CycleContextData context(List<FileMutation> writes, List<String> deletes) {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("output")
                .lastAttemptId("attempt-1")
                .currentSubGoalId("subgoal")
                .evolutionOutcome(new EvolutionOutcome(writes, deletes, "", ""))
                .build();
    }
}
