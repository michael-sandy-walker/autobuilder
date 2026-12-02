package com.walpro.autobuilder.kernel.domain.artifact.change;

import java.util.List;

public record ArtifactChangeSet(
        List<ArtifactChange> changes
) {

    public ArtifactChangeSet {
        changes = List.copyOf(changes);

        if (changes.isEmpty()) {
            throw new IllegalArgumentException(
                    "Empty change set"
            );
        }

        long distinctArtifacts = changes.stream()
                .map(ArtifactChange::artifactId)
                .distinct()
                .count();

        if (distinctArtifacts != changes.size()) {
            throw new IllegalArgumentException(
                    "Duplicate artifact changes"
            );
        }
    }
}