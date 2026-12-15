package com.walpro.autobuilder.kernel.event.artifact;

import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ArtifactRegistered(
        Artifact artifact
) implements DomainEvent {}