package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.domain.DomainVersion;

public record PolicyVersion(String value)
        implements DomainVersion<String> {

    public PolicyVersion {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Policy version is required"
            );
        }
    }
}