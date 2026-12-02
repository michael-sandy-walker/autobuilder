package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.DomainReference;

public record ArtifactReference(
        ArtifactId id,
        ArtifactVersion version
) implements DomainReference<ArtifactId, ArtifactVersion> {}