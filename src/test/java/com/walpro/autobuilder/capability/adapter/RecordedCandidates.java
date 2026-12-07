package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.lifecycle.CycleContextData;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Test fixture: a candidate record as the cycle state describes it, written where evaluation reads it. Evolution no
 * longer records candidates this way (T4-ME: they are journal proposals); tests of evaluation and the probe that need a
 * recorded candidate without a journal use this.
 */
public final class RecordedCandidates {
    private RecordedCandidates() {}

    /** The record's id, or empty when the cycle state describes no candidate that can be recorded. */
    public static Optional<UUID> record(LegacyCandidateObserver observer, CycleContextData context) {
        try {
            var observation = observer.inspect(context, UUID.randomUUID(), Instant.now());
            if (observation.isEmpty()) return Optional.empty();
            observer.writeObservation(observer.storageDirectory().resolve(observation.get().id() + ".json"), observation.get());
            return Optional.of(observation.get().id());
        } catch (java.io.IOException | RuntimeException e) {
            return Optional.empty();
        }
    }
}
