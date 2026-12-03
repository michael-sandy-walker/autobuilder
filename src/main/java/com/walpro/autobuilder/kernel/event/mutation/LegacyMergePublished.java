package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Observes the exact changes made by the legacy publisher during the transition to fenced writes. */
public record LegacyMergePublished(UUID stagedId, String cycle, Set<String> contributingCycles,
                                   Map<String, MutationId> matchedMutations, ArtifactChangeSet changes)
        implements DomainEvent {
    public LegacyMergePublished {
        contributingCycles = Set.copyOf(contributingCycles);
        matchedMutations = Map.copyOf(matchedMutations);
    }
}
