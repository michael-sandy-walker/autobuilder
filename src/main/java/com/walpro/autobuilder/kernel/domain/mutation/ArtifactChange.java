package com.walpro.autobuilder.kernel.domain.mutation;

import com.walpro.autobuilder.kernel.domain.artifact.*;

public record ArtifactChange(
        ArtifactId artifactId,
        VersionId baseVersion,
        ArtifactReference candidate
) {

    public ArtifactChange {
        if (!artifactId.equals(candidate.id())) {
            throw new IllegalArgumentException(
                    "Candidate artifact identity mismatch"
            );
        }

        if (baseVersion.equals(candidate.version())) {
            throw new IllegalArgumentException(
                    "Candidate must have a new version"
            );
        }
    }
}