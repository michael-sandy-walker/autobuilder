package com.walpro.autobuilder.kernel.event;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Adds sequence, schema, actor and tracing metadata to a domain event for journaling.
 * Consumers can use this metadata to order and attribute committed outcomes.
 */
public record EventEnvelope(
        EventId eventId,
        UUID commandId,
        UUID correlationId,
        Optional<EventId> causationId,
        long sequence,
        int schemaVersion,
        String eventType,
        ActorId actor,
        Instant occurredAt,
        DomainEvent payload
) {}