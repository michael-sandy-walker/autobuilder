package com.walpro.autobuilder.kernel.command;

import java.time.Instant;
import java.util.UUID;

/**
 * Carries submission identity and trace information. The intended journal uses
 * the command ID for deduplication and the expected revision for concurrency control.
 */
public record CommandMetadata(
        UUID commandId,
        UUID correlationId,
        UUID causationId,
        long expectedRevision,
        Instant submittedAt
) {}