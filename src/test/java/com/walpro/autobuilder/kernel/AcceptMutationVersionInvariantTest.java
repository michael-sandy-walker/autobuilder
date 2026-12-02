package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactType;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.content.ContentId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.invariant.mutation.AcceptMutationVersionInvariant;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AcceptMutationVersionInvariantTest {

    private final Artifact artifact = new Artifact(
            ArtifactId.random(), new ArtifactType("autobuilder", "file", 1),
            "example.txt", Optional.empty(), Map.of()
    );
    private final ArtifactVersion original = new ArtifactVersion("v1");
    private final ArtifactVersion updated = new ArtifactVersion("v2");
    private final ArtifactReference base = new ArtifactReference(artifact.id(), original);
    private final ActorId actor = ActorId.random();

    @Test
    void creationRequiresAnUnregisteredIdentity() {
        var creation = new ArtifactCreation(artifact, revision(original, Set.of()));

        assertThat(validate(creation, Map.of())).isEmpty();
        assertThat(validate(creation, Map.of(artifact.id(), artifact)))
                .extracting(Violation::code)
                .containsExactly(RejectionCode.ARTIFACT_ALREADY_EXISTS);
    }

    @Test
    void modificationRequiresACurrentBaseAndValidLineage() {
        var modification = new ArtifactModification(base, revision(updated, Set.of(base)));

        assertThat(validate(modification, registeredAt(original))).isEmpty();
        assertThat(validate(modification, registeredAt(updated)))
                .extracting(Violation::code)
                .containsExactly(RejectionCode.STALE_ARTIFACT_VERSION);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactModification(base, revision(updated, Set.of())));
    }

    @Test
    void deletionRequiresACurrentBase() {
        var deletion = new ArtifactDeletion(base);

        assertThat(validate(deletion, registeredAt(original))).isEmpty();
        assertThat(validate(deletion, registeredAt(updated)))
                .extracting(Violation::code)
                .containsExactly(RejectionCode.STALE_ARTIFACT_VERSION);
        assertThat(validate(deletion, Map.of(artifact.id(), artifact)))
                .extracting(Violation::code)
                .containsExactly(RejectionCode.STALE_ARTIFACT_VERSION);
    }

    @Test
    void changeSetRejectsMultipleChangesToOneArtifact() {
        var deletion = new ArtifactDeletion(base);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ArtifactChangeSet(List.of(deletion, deletion)));
    }

    private Map<ArtifactId, Artifact> registeredAt(ArtifactVersion version) {
        return Map.of(artifact.id(), artifact.withVersion(version));
    }

    private ArtifactRevision revision(ArtifactVersion version, Set<ArtifactReference> predecessors) {
        var digest = new ContentDigest("sha256", version.value());
        return new ArtifactRevision(
                new ArtifactReference(artifact.id(), version),
                new ContentReference(new ContentId(digest), "text/plain", 10),
                predecessors, actor, Instant.EPOCH
        );
    }

    private List<Violation> validate(ArtifactChange change, Map<ArtifactId, Artifact> artifacts) {
        var id = MutationId.random();
        var proposal = new MutationProposal(
                id, GoalId.random(), ExecutionAttemptId.random(), actor,
                new ArtifactChangeSet(List.of(change)), "test candidate", Instant.EPOCH
        );
        var mutation = new Mutation(proposal, MutationStatus.PROPOSED, Optional.empty());
        var snapshot = new KernelSnapshot(
                0, Map.of(), Set.of(), artifacts, Map.of(id, mutation),
                Map.of(), List.of(), List.of(), Map.of(), Map.of(),
                Map.of(), Map.of(), Map.of(), Map.of(), Set.of()
        );
        var metadata = new CommandMetadata(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), snapshot.revision(), Instant.EPOCH
        );
        return new AcceptMutationVersionInvariant().validate(
                new AcceptMutationCommand(metadata, id, Set.of(), "test decision"), snapshot
        );
    }
}
