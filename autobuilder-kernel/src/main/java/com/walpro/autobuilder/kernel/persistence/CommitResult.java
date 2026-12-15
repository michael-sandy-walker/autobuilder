package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.event.EventEnvelope;

import java.util.List;

public sealed interface CommitResult {

    record Committed(
            long resultingRevision,
            List<EventEnvelope> events
    ) implements CommitResult {

        public Committed {
            events = List.copyOf(events);
        }
    }

    record Duplicate(
            long originalRevision,
            List<EventEnvelope> originalEvents
    ) implements CommitResult {

        public Duplicate {
            originalEvents =
                    List.copyOf(originalEvents);
        }
    }

    record Conflict(
            long expectedRevision,
            long actualRevision
    ) implements CommitResult {}
}