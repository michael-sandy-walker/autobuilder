package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.event.EventEnvelope;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port for atomic append at an expected revision and for reading ordered events.
 * Implementations are expected to distinguish a committed command, a replay of a
 * previous command ID and a revision conflict via {@link CommitResult}.
 */
public interface EventJournal {

    /** Returns the committed batch for a command ID, if any. */
    Optional<CommitResult.Duplicate> findCommand(UUID commandId);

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