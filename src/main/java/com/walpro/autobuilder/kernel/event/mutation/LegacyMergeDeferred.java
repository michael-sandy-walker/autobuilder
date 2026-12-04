package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

/** Records one merge attempt that ended with these accepted candidates still unpublished. */
public record LegacyMergeDeferred(String cycle, Set<MutationId> candidates, String reason) implements DomainEvent {
    public LegacyMergeDeferred {
        candidates = Set.copyOf(candidates);
    }
}
