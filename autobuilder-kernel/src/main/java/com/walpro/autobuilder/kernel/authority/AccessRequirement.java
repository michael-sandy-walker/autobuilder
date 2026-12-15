package com.walpro.autobuilder.kernel.authority;

import com.walpro.autobuilder.kernel.domain.authority.*;

public record AccessRequirement(
        Permission permission,
        ResourceReference resource
) {}