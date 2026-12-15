package com.walpro.autobuilder.kernel.domain.artifact.change;

import com.walpro.autobuilder.kernel.domain.artifact.*;

public record ArtifactDeletion(
        ArtifactReference base
) implements ArtifactChange {

    @Override
    public ArtifactId artifactId() {
        return base.id();
    }
}