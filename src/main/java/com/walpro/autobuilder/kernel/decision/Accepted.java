package com.walpro.autobuilder.kernel.decision;

import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.List;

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