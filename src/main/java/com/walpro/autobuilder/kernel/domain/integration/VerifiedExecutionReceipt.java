package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;

public record VerifiedExecutionReceipt(
        ExecutionReceipt receipt,
        ActorId verifiedBy,
        CapabilityReference verifier,
        Instant verifiedAt
) {}