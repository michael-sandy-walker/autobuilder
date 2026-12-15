package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.authority.PermissionRequirement;

import java.util.Set;

/**
 * Describes a versioned capability’s provided and required types, input and
 * output contracts, and permission requirements for registration and selection.
 */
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