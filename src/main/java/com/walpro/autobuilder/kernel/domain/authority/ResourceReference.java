package com.walpro.autobuilder.kernel.domain.authority;

public record ResourceReference(
        String resourceType,
        String resourceId
) {}