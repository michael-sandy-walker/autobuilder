package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

/**
 * Reconstructs state from the journal and a trusted, fixed revision-zero seed.
 * Callers reopening a journal must supply the same seed.
 */
public final class ReplayingStateRepository implements StateRepository {

    private final KernelSnapshot seed;
    private final EventJournal journal;
    private final KernelEventReducer reducer;

    public ReplayingStateRepository(KernelSnapshot seed, EventJournal journal, KernelEventReducer reducer) {
        if (seed.revision() != 0) {
            throw new IllegalArgumentException("Expected a revision-zero seed");
        }
        this.seed = seed;
        this.journal = journal;
        this.reducer = reducer;
    }

    @Override
    public KernelSnapshot load() {
        var snapshot = seed;
        for (var event : journal.readAfter(seed.revision(), Integer.MAX_VALUE)) {
            snapshot = reducer.apply(snapshot, event);
        }
        return snapshot;
    }
}
