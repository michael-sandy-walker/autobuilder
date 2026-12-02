package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.*;

public record ContractType(
        String namespace,
        String name,
        int schemaVersion
) implements TypeReference {

    public ContractType {
        TypeReferences.validate(
                namespace, name, schemaVersion
        );
    }
}