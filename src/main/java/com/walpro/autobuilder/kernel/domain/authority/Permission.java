package com.walpro.autobuilder.kernel.domain.authority;

public record Permission(
        String namespace,
        String operation
) {}