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
    /**
     * The envelope schema this build writes. 2 (2026-12-09, T4-MJ): a goal definition carries its planning; a schema 1
     * event reads with none. 3 (2026-12-22, T4-ME): a capability descriptor may name its verification procedure; an
     * older event reads with none. A journal from a newer build is refused, not guessed at.
     */
    public static final int CURRENT_SCHEMA_VERSION = 3;

    /** The oldest envelope schema this build still reads. */
    public static final int OLDEST_READ_SCHEMA_VERSION = 1;

    /** Creates an envelope for a new event emitted by this build. */
    public static EventEnvelope current(EventId eventId, UUID commandId, UUID correlationId,
                                        Optional<EventId> causationId, long sequence, ActorId actor,
                                        Instant occurredAt, DomainEvent payload) {
        return new EventEnvelope(eventId, commandId, correlationId, causationId, sequence, CURRENT_SCHEMA_VERSION,
                payload.getClass().getSimpleName(), actor, occurredAt, payload);
    }

    /** Refuses an event whose schema this build does not read, naming what was found and where. */
    public void requireSupportedSchema() {
        if (schemaVersion < OLDEST_READ_SCHEMA_VERSION || schemaVersion > CURRENT_SCHEMA_VERSION) {
            throw new IllegalStateException("Unsupported event schema version " + schemaVersion + " for " + eventType
                    + " at sequence " + sequence + "; this build reads versions " + OLDEST_READ_SCHEMA_VERSION + " to "
                    + CURRENT_SCHEMA_VERSION);
        }
    }
}
