package com.walpro.autobuilder.kernel.domain.artifact.change;

import com.walpro.autobuilder.kernel.domain.artifact.*;

public record ArtifactCreation(
        Artifact artifact,
        ArtifactRevision candidate
) implements ArtifactChange {

    public ArtifactCreation {
        if (!artifact.id().equals(
                candidate.reference().id())) {

            throw new IllegalArgumentException(
                    "Artifact identity mismatch"
            );
        }

        if (artifact.currentVersion().isPresent()) {
            throw new IllegalArgumentException(
                    "Artifact is already versioned"
            );
        }
    }

    @Override
    public ArtifactId artifactId() {
        return artifact.id();
    }
}