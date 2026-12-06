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
) {
    /** The only envelope schema this build writes and reads. A journal from a newer build is refused, not guessed at. */
    public static final int CURRENT_SCHEMA_VERSION = 1;

    /** Creates an envelope for a new event emitted by this build. */
    public static EventEnvelope current(EventId eventId, UUID commandId, UUID correlationId,
                                        Optional<EventId> causationId, long sequence, ActorId actor,
                                        Instant occurredAt, DomainEvent payload) {
        return new EventEnvelope(eventId, commandId, correlationId, causationId, sequence, CURRENT_SCHEMA_VERSION,
                payload.getClass().getSimpleName(), actor, occurredAt, payload);
    }

    /** Refuses an event whose schema this build does not read, naming what was found and where. */
    public void requireSupportedSchema() {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalStateException("Unsupported event schema version " + schemaVersion + " for " + eventType
                    + " at sequence " + sequence + "; this build reads version " + CURRENT_SCHEMA_VERSION);
        }
    }
}
