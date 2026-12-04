package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;

import java.time.Instant;
import java.util.Optional;

public record RegisteredCapability(
        CapabilityDescriptor descriptor,
        ArtifactReference implementation,
        ContentDigest implementationDigest,
        ContentDigest descriptorDigest,
        ActorId registeredBy,
        ActorId executor,
        CapabilityStatus status,
        Optional<CapabilityCertification> certification
) {
    public RegisteredCapability certified(CapabilityCertification certificate) {
        return new RegisteredCapability(descriptor, implementation, implementationDigest, descriptorDigest,
                registeredBy, executor, CapabilityStatus.CERTIFIED, Optional.of(certificate));
    }

    public RegisteredCapability withStatus(CapabilityStatus next) {
        return new RegisteredCapability(descriptor, implementation, implementationDigest, descriptorDigest,
                registeredBy, executor, next, certification);
    }

    public boolean eligibleAt(Instant at) {
        return status == CapabilityStatus.ACTIVE && certification.filter(certificate ->
                !at.isBefore(certificate.certifiedAt()) && at.isBefore(certificate.validUntil())).isPresent();
    }
}
