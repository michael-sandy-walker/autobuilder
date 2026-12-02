package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CandidateManifestCaptureTest {
    @TempDir
    Path directory;

    private final UUID project = UUID.randomUUID();
    private final ActorId author = ActorId.random();

    @Test
    void capturesExactBytesAndPreservesBaseReferencesAcrossCaptureInstances() throws Exception {
        var store = new FileContentStore(directory);
        var capture = new CandidateManifestCapture(store);
        var original = Map.of("b-edit", new byte[]{1, 2}, "c-delete", new byte[]{3});
        var initial = capture.capture(project, Map.of(), original, author, Instant.EPOCH).orElseThrow();
        var before = Map.of(
                "b-edit", ((ArtifactCreation) initial.changes().getFirst()).candidate(),
                "c-delete", ((ArtifactCreation) initial.changes().getLast()).candidate()
        );
        var bytes = new byte[]{0, -1, 3};
        var after = Map.of("a-create", new byte[]{9}, "b-edit", bytes);

        var manifest = capture.capture(project, before, after, author, Instant.EPOCH).orElseThrow();
        assertThat(manifest.changes()).hasSize(3);
        assertThat(manifest.changes().get(0)).isInstanceOf(ArtifactCreation.class);
        var edit = (ArtifactModification) manifest.changes().get(1);
        assertThat(edit.base()).isEqualTo(before.get("b-edit").reference());
        assertThat(manifest.changes().getLast()).isEqualTo(new ArtifactDeletion(before.get("c-delete").reference()));

        var reopenedStore = new FileContentStore(directory);
        var reopened = new CandidateManifestCapture(reopenedStore);
        assertThat(reopened.capture(project, before, after, author, Instant.EPOCH)).contains(manifest);
        assertThat(reopened.capture(project, before, original, author, Instant.EPOCH)).isEmpty();
        try (var stored = reopenedStore.retrieve(edit.candidate().content().id())) {
            assertThat(stored.readAllBytes()).containsExactly(bytes);
        }
    }

    @Test
    void keepsProjectsDistinctAndRejectsTraversalAndMismatchedBases() {
        var capture = new CandidateManifestCapture(new FileContentStore(directory));

        assertThat(capture.artifactId(project, "src/value"))
                .isNotEqualTo(capture.artifactId(UUID.randomUUID(), "src/value"));
        assertThatIllegalArgumentException().isThrownBy(() -> capture.artifactId(project, "../value"));
        assertThatIllegalArgumentException().isThrownBy(() -> capture.artifactId(project, "src/./value"));

        var initial = capture.capture(project, Map.of(), Map.of("a", new byte[]{1}), author, Instant.EPOCH)
                .orElseThrow();
        ArtifactRevision revision = ((ArtifactCreation) initial.changes().getFirst()).candidate();
        assertThatIllegalArgumentException().isThrownBy(() ->
                capture.capture(project, Map.of("b", revision), Map.of(), author, Instant.EPOCH));
    }
}
