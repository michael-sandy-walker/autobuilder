package com.walpro.autobuilder.kernel.domain.artifact.change;

import com.walpro.autobuilder.kernel.domain.artifact.*;

public record ArtifactModification(
        ArtifactReference base,
        ArtifactRevision candidate
) implements ArtifactChange {

    public ArtifactModification {
        if (!base.id().equals(
                candidate.reference().id())) {

            throw new IllegalArgumentException(
                    "Artifact identity mismatch"
            );
        }

        if (base.equals(candidate.reference())) {
            throw new IllegalArgumentException(
                    "Candidate must have a new version"
            );
        }

        if (!candidate.predecessors().contains(base)) {
            throw new IllegalArgumentException(
                    "Candidate must reference its base"
            );
        }
    }

    @Override
    public ArtifactId artifactId() {
        return base.id();
    }
}