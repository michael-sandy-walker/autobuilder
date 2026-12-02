package com.walpro.autobuilder.kernel.domain.integration;

import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Reports the executor’s claimed results, including the actual artifact revisions
 * and fencing tokens. A trusted verifier is expected to validate this receipt.
 */
public record ExecutionReceipt(
        UUID receiptId,
        IntegrationId integrationId,
        ActorId executor,
        Map<ArtifactId, Long> fencingTokens,
        Map<ArtifactId, ArtifactReference> actualResults,
        ContentReference executionReport,
        Instant executedAt
) {

    public ExecutionReceipt {
        fencingTokens = Map.copyOf(fencingTokens);
        actualResults = Map.copyOf(actualResults);
    }
}