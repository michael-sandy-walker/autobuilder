package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.event.DomainEvent;

/**
 * Observes live changes a legacy writer made outside a staged merge (a test quarantine or restoration, an in-place
 * merge, a publication whose record failed), so the journal's current versions keep following the live tree.
 */
public record LegacyLiveChangeObserved(ArtifactChangeSet changes) implements DomainEvent {}
