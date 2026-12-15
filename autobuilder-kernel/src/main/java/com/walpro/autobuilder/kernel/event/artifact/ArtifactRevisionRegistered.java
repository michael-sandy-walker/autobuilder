package com.walpro.autobuilder.kernel.event.artifact;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ArtifactRevisionRegistered(
        ArtifactRevision revision
) implements DomainEvent {}