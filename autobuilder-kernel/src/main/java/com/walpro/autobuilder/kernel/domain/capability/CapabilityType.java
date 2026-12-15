package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record CapabilityType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public CapabilityType {
        TypeReference.validate(
                namespace, name, schemaVersion
        );
    }
}