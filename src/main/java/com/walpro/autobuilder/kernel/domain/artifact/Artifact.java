package com.walpro.autobuilder.kernel.domain.artifact;

import java.util.Map;
import java.util.Optional;

/**
 * Stable artifact identity and its current version pointer. An artifact revision
 * records the content and lineage for a specific version.
 */
public record Artifact(
        ArtifactId id,
        ArtifactType type,
        String name,
        Optional<ArtifactVersion> currentVersion,
        Map<String, String> metadata
) {

    public Artifact {
        metadata = Map.copyOf(metadata);
    }

    public Artifact withVersion(ArtifactVersion version) {
        return new Artifact(
                id,
                type,
                name,
                Optional.of(version),
                metadata
        );
    }

    public Optional<ArtifactReference> currentReference() {
        return currentVersion.map(
                version -> new ArtifactReference(id, version)
        );
    }
}