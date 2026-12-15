package com.walpro.autobuilder.kernel.domain.evidence;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record EvidenceType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public EvidenceType {
        TypeReference.validate(namespace, name, schemaVersion);
    }
}
