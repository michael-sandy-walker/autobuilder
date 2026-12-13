package com.walpro.autobuilder.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class LegacyMergeObserverTest {
    @TempDir
    Path project;

    private LegacyMergeObserver observer;
    private CycleContextData context;

    @BeforeEach
    void createOutput() throws Exception {
        Files.createDirectory(project.resolve("output"));
        var files = new FileService(project.toString(), new ObjectMapper());
        observer = new LegacyMergeObserver(files, new LegacyCandidateObserver(files),
                new LegacyJournalContributors(LegacyProjectKernelFixture.legacyKernel(files)));
        context = CycleContextData.builder().outputPath("output").cycleName("merge-cycle").build();
    }

    @Test
    void preservesSynthesisAndRecordsSuccessfulRollbackOfItsWrites() throws Exception {
        write("edit.txt", "synthesized");
        write("new.txt", "created");
        var staged = observer.staged(context, Map.of("edit.txt", "original", "delete.txt", "deleted"),
                Set.of("new.txt"), List.of("edit.txt", "new.txt"), Set.of("delete.txt"),
                Set.of("first", "second")).orElseThrow();
        var persisted = read("merge-staged-" + staged.id(), LegacyMergeObserver.Staged.class);
        assertThat(persisted.contributingCycles()).containsExactlyInAnyOrder("first", "second");
        var changes = persisted.synthesizedChanges().orElseThrow().changes();
        assertThat(changes).hasExactlyElementsOfTypes(
                ArtifactDeletion.class, ArtifactModification.class, ArtifactCreation.class
        );
        var edit = (ArtifactModification) changes.get(1);
        var content = new FileContentStore(project.resolve("meta/kernel-shadow/content"));
        try (var bytes = content.retrieve(edit.candidate().content())) {
            assertThat(new String(bytes.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo("synthesized");
        }
        assertThat(Files.exists(project.resolve("meta/kernel-shadow/merge-outcome-" + staged.id() + ".json")))
                .isFalse();

        write("edit.txt", "original");
        write("delete.txt", "deleted");
        Files.delete(project.resolve("output/new.txt"));
        var build = new BuildOutcome(BuildResult.COMPILE_ERROR, "failed", 10, "mvn compile", "merge-cycle");
        observer.completed(context, staged, build, true);

        var outcome = read("merge-outcome-" + staged.id(), LegacyMergeObserver.Outcome.class);
        assertThat(outcome.rollbackReported()).isTrue();
        assertThat(outcome.remainingChanges()).isEmpty();
        assertThat(outcome.build()).isEqualTo(build);
    }

    @Test
    void recordsBytesLeftBehindEvenWhenLegacyReportsRollback() throws Exception {
        write("edit.txt", "synthesized");
        var staged = observer.staged(context, Map.of("edit.txt", "original"), Set.of(),
                List.of("edit.txt"), Set.of(), Set.of("first")).orElseThrow();

        write("edit.txt", "left behind");
        observer.completed(context, staged, null, true);
        var outcome = read("merge-outcome-" + staged.id(), LegacyMergeObserver.Outcome.class);

        assertThat(outcome.rollbackReported()).isTrue();
        assertThat(outcome.remainingChanges()).isPresent();
        assertThat(outcome.remainingChanges()).isNotEqualTo(staged.synthesizedChanges());
        assertThat(Files.readString(project.resolve("output/edit.txt"))).isEqualTo("left behind");
    }

    private <T> T read(String file, Class<T> type) throws Exception {
        return KernelPersistenceJson.createMapper()
                .readValue(project.resolve("meta/kernel-shadow/" + file + ".json").toFile(), type);
    }

    private void write(String file, String text) throws Exception {
        Files.writeString(project.resolve("output/" + file), text);
    }
}
