package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record CriterionType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public CriterionType {
        TypeReference.validate(namespace, name, schemaVersion);
    }
}
