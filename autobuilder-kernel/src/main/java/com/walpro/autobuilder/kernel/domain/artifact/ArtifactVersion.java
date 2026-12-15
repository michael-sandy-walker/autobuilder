package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.DomainVersion;

public record ArtifactVersion(String value)
        implements DomainVersion<String> {

    public ArtifactVersion {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Artifact version is required"
            );
        }
    }
}