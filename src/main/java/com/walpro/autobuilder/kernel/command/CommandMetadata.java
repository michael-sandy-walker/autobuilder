package com.walpro.autobuilder.kernel.command;

import java.time.Instant;
import java.util.UUID;

public record CommandMetadata(
        UUID commandId,
        UUID correlationId,
        UUID causationId,
        long expectedRevision,
        Instant submittedAt
) {}