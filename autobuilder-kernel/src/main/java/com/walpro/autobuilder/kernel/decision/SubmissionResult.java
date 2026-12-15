package com.walpro.autobuilder.kernel.decision;

import com.walpro.autobuilder.kernel.event.EventEnvelope;

import java.util.List;

/** A synchronous submission returns a committed revision or a rejection. */
public sealed interface SubmissionResult {

    record Committed(long revision, List<EventEnvelope> events, boolean duplicate)
            implements SubmissionResult {
        public Committed {
            events = List.copyOf(events);
        }
    }

    record Denied(Rejected rejection) implements SubmissionResult {}
}
