package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;

/**
 * Records the expected base version and the executor’s exclusive claim for an
 * integration. The execution adapter is intended to enforce the fencing token
 * when writing so a stale worker cannot apply changes after losing its claim.
 */
public record ArtifactReservation(
        ArtifactId artifactId,
        IntegrationId integrationId,
        ArtifactVersion expectedBaseVersion,
        ActorId reservedFor,
        long fencingToken,
        Instant expiresAt
) {}