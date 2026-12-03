package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;
import java.util.UUID;

/** Records that accepted candidates failed the staged merge build before they could be published. */
public record LegacyMergeRejected(UUID stagedId, Set<MutationId> contributors) implements DomainEvent {
    public LegacyMergeRejected {
        contributors = Set.copyOf(contributors);
    }
}
