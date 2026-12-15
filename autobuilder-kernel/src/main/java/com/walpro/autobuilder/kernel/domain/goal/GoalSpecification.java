package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.util.List;
import java.util.Set;

public record GoalSpecification(
        String title,
        String objective,
        Set<ArtifactId> targetArtifacts,
        List<ContentReference> supportingSpecifications
) {

    public GoalSpecification {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException(
                    "Goal title is required"
            );
        }

        if (objective == null || objective.isBlank()) {
            throw new IllegalArgumentException(
                    "Goal objective is required"
            );
        }

        targetArtifacts = Set.copyOf(targetArtifacts);

        supportingSpecifications =
                List.copyOf(supportingSpecifications);
    }
}