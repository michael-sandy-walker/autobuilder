package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.event.EventEnvelope;

import java.util.List;
import java.util.UUID;

public interface EventJournal {

    CommitResult appendAtomically(
            UUID commandId,
            long expectedRevision,
            List<EventEnvelope> events
    );

    List<EventEnvelope> readAfter(
            long revision,
            int limit
    );
}