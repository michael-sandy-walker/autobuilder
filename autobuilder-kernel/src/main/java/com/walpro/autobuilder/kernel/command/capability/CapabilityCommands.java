package com.walpro.autobuilder.kernel.command.capability;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;

import java.time.Instant;
import java.util.UUID;

/** Admissions for one exact implementation of a versioned capability. */
public final class CapabilityCommands {
    private CapabilityCommands() {}

    public record Register(CommandMetadata metadata, CapabilityDescriptor descriptor,
                           ArtifactReference implementation, ContentDigest implementationDigest) implements KernelCommand {}

    public record Certify(CommandMetadata metadata, CapabilityReference capability,
                          ContentDigest testedImplementation, ContentDigest testedDescriptor,
                          Evidence report, Instant validUntil) implements KernelCommand {}

    public record Promote(CommandMetadata metadata, CapabilityReference capability,
                          UUID certificationId, String rationale) implements KernelCommand {}

    public record Revoke(CommandMetadata metadata, CapabilityReference capability, String rationale) implements KernelCommand {}

    /** Takes an active version out of selection, reversibly: it stays certified, and can be resumed. */
    public record Suspend(CommandMetadata metadata, CapabilityReference capability, String rationale) implements KernelCommand {}

    /** Puts a suspended version back into selection while its certificate holds -- a rollback's step. */
    public record Resume(CommandMetadata metadata, CapabilityReference capability, String rationale) implements KernelCommand {}
}
