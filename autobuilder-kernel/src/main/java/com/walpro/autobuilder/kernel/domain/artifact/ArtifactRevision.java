package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.time.Instant;
import java.util.Set;

/**
 * Associates a versioned artifact reference with stored content, predecessor
 * revisions and creation provenance.
 */
public record ArtifactRevision(
        ArtifactReference reference,
        ContentReference content,
        Set<ArtifactReference> predecessors,
        ActorId createdBy,
        Instant createdAt
) {

    public ArtifactRevision {
        predecessors = Set.copyOf(predecessors);
    }
}