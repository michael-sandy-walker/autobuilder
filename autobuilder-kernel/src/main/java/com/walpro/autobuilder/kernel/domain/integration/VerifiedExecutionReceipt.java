package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;

/**
 * Attaches verifier provenance to an execution receipt. Verification of the
 * resulting artifacts and their evidence is modeled separately.
 */
public record VerifiedExecutionReceipt(
        ExecutionReceipt receipt,
        ActorId verifiedBy,
        CapabilityReference verifier,
        Instant verifiedAt
) {}