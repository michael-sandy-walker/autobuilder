package com.walpro.autobuilder.core.service;

/**
 * A known violation for {@code ArchitectureRulesTest}: a class that starts a cycle itself instead of asking the run
 * coordinator, so the cycle runs without the run lock and beside the operator's commands.
 */
public final class CycleStartedAroundTheCoordinator {

    private final AutobuilderService service;

    CycleStartedAroundTheCoordinator(AutobuilderService service) {
        this.service = service;
    }

    boolean cycleNow() {
        return service.runCycle(true);
    }
}
