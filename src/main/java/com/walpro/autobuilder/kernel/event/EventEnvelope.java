package com.walpro.autobuilder.kernel.event;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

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