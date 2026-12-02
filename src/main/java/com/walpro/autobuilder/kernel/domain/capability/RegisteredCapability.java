package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;

import java.util.Optional;

public record RegisteredCapability(
        CapabilityDescriptor descriptor,
        ArtifactReference implementation,
        CapabilityStatus status,
        Optional<CapabilityCertification> certification
) {}