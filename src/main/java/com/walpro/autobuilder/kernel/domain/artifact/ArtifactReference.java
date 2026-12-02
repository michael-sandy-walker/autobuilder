package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.DomainReference;

/**
 * Identifies one version of a stable artifact. Use it when evidence or a change
 * needs to refer to specific content over time.
 */
public record ArtifactReference(
        ArtifactId id,
        ArtifactVersion version
) implements DomainReference<ArtifactId, ArtifactVersion> {}