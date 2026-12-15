package com.walpro.autobuilder.kernel.domain.artifact;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record ArtifactType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public ArtifactType {
        TypeReference.validate(namespace, name, schemaVersion);
    }
}
