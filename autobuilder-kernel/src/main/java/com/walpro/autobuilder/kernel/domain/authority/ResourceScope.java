package com.walpro.autobuilder.kernel.domain.authority;

import java.util.Set;

public record ResourceScope(
        Set<ResourceReference> resources
) {

    public ResourceScope {
        resources = Set.copyOf(resources);
    }

    public boolean contains(ResourceReference resource) {
        return resources.contains(resource);
    }
}