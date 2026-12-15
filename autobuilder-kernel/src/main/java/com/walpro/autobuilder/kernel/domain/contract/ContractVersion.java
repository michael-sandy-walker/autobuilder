package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.DomainVersion;

public record ContractVersion(String value) implements DomainVersion<String> {

    public ContractVersion {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Contract version is required");
        }
    }
}
