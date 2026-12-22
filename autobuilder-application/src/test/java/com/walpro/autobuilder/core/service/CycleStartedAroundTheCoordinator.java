package com.walpro.autobuilder.core.service;

/**
 * A known violation for {@code ArchitectureRulesTest}: a class that starts a cycle itself instead of asking the run
 * coordinator, so the cycle runs without the run lock and beside the operator's commands.
 */
public final class CycleStartedAroundTheCoordinator {

    private final CycleCoordinator cycles;

    CycleStartedAroundTheCoordinator(CycleCoordinator cycles) {
        this.cycles = cycles;
    }

    boolean cycleNow() {
        return cycles.run(null, false, true).ran();
    }
}
