package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.authority.PermissionRequirement;

import java.util.Set;

public record CapabilityDescriptor(
        CapabilityReference reference,
        String description,
        Set<CapabilityType> provides,
        Set<CapabilityType> requires,
        Set<CapabilityContract> contracts,
        Set<PermissionRequirement> permissions
) {

    public CapabilityDescriptor {
        provides = Set.copyOf(provides);
        requires = Set.copyOf(requires);
        contracts = Set.copyOf(contracts);
        permissions = Set.copyOf(permissions);
    }

    public CapabilityId id() {
        return reference.id();
    }

    public CapabilityVersion version() {
        return reference.version();
    }
}