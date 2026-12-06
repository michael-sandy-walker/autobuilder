package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.TypeReference;

public record ContractType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public ContractType {
        TypeReference.validate(
                namespace, name, schemaVersion
        );
    }
}