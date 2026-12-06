package com.walpro.autobuilder.kernel.event.artifact;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record ArtifactDeleted(
        ArtifactReference previous,
        IntegrationId integrationId
) implements DomainEvent {}