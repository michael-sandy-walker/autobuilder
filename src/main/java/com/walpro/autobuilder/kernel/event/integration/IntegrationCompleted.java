package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.*;
import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Map;

public record IntegrationCompleted(
        IntegrationId integrationId,
        Map<ArtifactId, ArtifactReference> resultingArtifacts
) implements DomainEvent {

    public IntegrationCompleted {
        resultingArtifacts =
                Map.copyOf(resultingArtifacts);
    }
}