package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.authority.PermissionRequirement;

import java.util.Optional;
import java.util.Set;

/**
 * Describes a versioned capability’s provided and required types, input and
 * output contracts, and permission requirements for registration and selection.
 *
 * @param verification how a version is checked before it is certified; a descriptor that names none cannot be certified
 */
public record CapabilityDescriptor(
        CapabilityReference reference,
        String description,
        Set<CapabilityType> provides,
        Set<CapabilityType> requires,
        Set<CapabilityContract> contracts,
        Set<PermissionRequirement> permissions,
        Optional<VerificationProcedure> verification
) {

    public CapabilityDescriptor {
        provides = Set.copyOf(provides);
        requires = Set.copyOf(requires);
        contracts = Set.copyOf(contracts);
        permissions = Set.copyOf(permissions);
        // A journal event of schema 2 or older has no such field.
        verification = verification == null ? Optional.empty() : verification;
    }

    /** A descriptor that names no verification procedure, as provider jars built before there was one call it. */
    public CapabilityDescriptor(CapabilityReference reference, String description, Set<CapabilityType> provides,
                                Set<CapabilityType> requires, Set<CapabilityContract> contracts,
                                Set<PermissionRequirement> permissions) {
        this(reference, description, provides, requires, contracts, permissions, Optional.empty());
    }

    public CapabilityId id() {
        return reference.id();
    }

    public CapabilityVersion version() {
        return reference.version();
    }
}