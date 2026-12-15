package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.DomainVersion;

public record CapabilityVersion(String value)
        implements DomainVersion<String> {

    public CapabilityVersion {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Capability version is required"
            );
        }
    }
}