package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.TypeReference;
import com.walpro.autobuilder.kernel.domain.TypeReferences;

public record CapabilityType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public CapabilityType {
        TypeReferences.validate(
                namespace, name, schemaVersion
        );
    }
}