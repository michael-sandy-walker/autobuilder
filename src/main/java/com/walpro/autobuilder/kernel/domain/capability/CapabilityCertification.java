package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Records the evidence and policy basis for certifying particular implementation
 * and descriptor digests, with an expiry for that certification.
 */
public record CapabilityCertification(
        UUID certificationId,
        CapabilityReference capability,
        ContentDigest implementationDigest,
        ContentDigest descriptorDigest,
        Set<EvidenceId> certificationEvidence,
        Set<PolicyReference> certificationPolicies,
        ActorId certifiedBy,
        Instant certifiedAt,
        Instant validUntil
) {

    public CapabilityCertification {
        certificationEvidence =
                Set.copyOf(certificationEvidence);

        certificationPolicies =
                Set.copyOf(certificationPolicies);
    }
}