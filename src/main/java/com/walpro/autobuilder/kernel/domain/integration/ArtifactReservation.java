package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;

public record ArtifactReservation(
        ArtifactId artifactId,
        IntegrationId integrationId,
        VersionId expectedBaseVersion,
        ActorId reservedFor,
        long fencingToken,
        Instant expiresAt
) {}