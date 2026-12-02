package com.walpro.autobuilder.kernel.event.artifact;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Optional;

public record ArtifactRevisionPublished(
        Optional<ArtifactReference> previous,
        ArtifactReference published,
        IntegrationId integrationId
) implements DomainEvent {}