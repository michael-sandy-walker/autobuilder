package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record ConstraintType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public ConstraintType {
        TypeReference.validate(namespace, name, schemaVersion);
    }
}
