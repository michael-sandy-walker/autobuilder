package com.walpro.autobuilder.kernel.domain.evidence;

import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;
import java.util.UUID;

/**
 * Records a validator’s finding for an evidence item and its payload digest.
 * The digest ties the finding to the particular content that was checked.
 */
public record EvidenceVerification(
        UUID verificationId,
        EvidenceId evidenceId,
        ContentDigest verifiedPayloadDigest,
        CapabilityReference validator,
        ActorId verifiedBy,
        VerificationStatus status,
        String explanation,
        Instant verifiedAt
) {}