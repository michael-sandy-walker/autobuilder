package com.walpro.autobuilder.kernel.domain.artifact;

public record VersionId(String value) {

    public VersionId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "Version must not be empty"
            );
        }
    }
}