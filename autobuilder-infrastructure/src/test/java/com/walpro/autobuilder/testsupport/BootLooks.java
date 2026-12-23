package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.run.goal.ClaimRefutation;

import java.util.List;
import java.util.Optional;

/** What a mocked start check saw. */
public final class BootLooks {
    private BootLooks() {}

    /** A look that established nothing but what it refuted, if anything. */
    public static BootGate.BootObservation saw(Optional<ClaimRefutation> refutation) {
        return new BootGate.BootObservation(false, List.of(), List.of(), 0L, refutation);
    }

    /** A look that refuted {@code what}, naming no criterion. */
    public static BootGate.BootObservation refuted(String what) {
        return saw(Optional.of(ClaimRefutation.unattributed(what)));
    }
}
