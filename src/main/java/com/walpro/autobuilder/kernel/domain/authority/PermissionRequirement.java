package com.walpro.autobuilder.kernel.domain.authority;

public record PermissionRequirement(
        Permission permission,
        String resourceType
) {}