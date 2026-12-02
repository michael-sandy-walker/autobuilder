package com.walpro.autobuilder.kernel.decision;

import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.List;

/**
 * Holds the events produced by a successful decision. The journal commit is a
 * separate step that determines whether they become authoritative.
 */
public record Accepted(
        List<DomainEvent> events
) implements KernelDecision {

    public Accepted {
        events = List.copyOf(events);
    }

    public static Accepted of(DomainEvent... events) {
        return new Accepted(List.of(events));
    }
}