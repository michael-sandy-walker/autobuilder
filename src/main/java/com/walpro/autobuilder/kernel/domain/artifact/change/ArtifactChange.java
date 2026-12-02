package com.walpro.autobuilder.kernel.domain.artifact.change;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;

public sealed interface ArtifactChange
        permits ArtifactCreation,
        ArtifactModification,
        ArtifactDeletion {

    ArtifactId artifactId();
}