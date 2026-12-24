package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.testsupport.Settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

/**
 * T3-BY: the mid-run preserve interval. The behaviour that matters is that a run killed from
 * OUTSIDE still leaves its best state on disk — measured over 64 runs, 4 ended after their peak
 * and every one scored 0, and all four were external kills where the terminal-only hook never
 * runs. These cover the arithmetic that decides when to pay for a preserve, because the cost is
 * a real build probe per candidate and getting the gate wrong is either a build on every cycle
 * or no preserve at all.
 */
class RecoveryCoordinatorMidRunPreserveTest {

    private RecoveryCoordinator serviceWithInterval(int interval) {
        // No collaborator: this arithmetic touches none.
        return new RecoveryCoordinator(Settings.of(v -> v.preserveIntervalCycles = interval),
                mock(com.walpro.autobuilder.core.checkpoint.RewindService.class),
                mock(com.walpro.autobuilder.core.checkpoint.RewindPolicy.class),
                mock(com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.class),
                mock(com.walpro.autobuilder.core.service.StopPolicy.class),
                mock(ProjectLifecycle.class),
                mock(com.walpro.autobuilder.core.persistence.PreservedArtifactService.class),
                mock(com.walpro.autobuilder.build.OperatorSuiteMeasure.class));
    }

    @Test
    void firesOnlyOnTheNthMergedCycle() {
        RecoveryCoordinator s = serviceWithInterval(3);
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
    }

    @Test
    void theIntervalIsBetweenPreservesNotSinceTheRunStarted() {
        RecoveryCoordinator s = serviceWithInterval(2);
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
        // Counter reset: the next fire is two merges later, not immediately.
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
    }

    @Test
    void unmergedCyclesNeitherFireNorAdvanceTheCounter() {
        // An unmerged cycle produced no new state; spending a build probe on it buys nothing,
        // and letting it advance the counter would preserve a state already preserved.
        RecoveryCoordinator s = serviceWithInterval(2);
        assertThat(s.dueForMidRunPreserve(false)).isFalse();
        assertThat(s.dueForMidRunPreserve(false)).isFalse();
        assertThat(s.dueForMidRunPreserve(false)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
    }

    @Test
    void zeroRestoresTheTerminalOnlyBehaviourThatShippedBeforeThis() {
        RecoveryCoordinator s = serviceWithInterval(0);
        for (int i = 0; i < 50; i++) {
            assertThat(s.dueForMidRunPreserve(true)).isFalse();
        }
    }

    @Test
    void aNegativeIntervalIsTreatedAsDisabledRatherThanFiringEveryCycle() {
        RecoveryCoordinator s = serviceWithInterval(-1);
        assertThat(s.dueForMidRunPreserve(true)).isFalse();
    }

    @Test
    void anIntervalOfOnePreservesOnEveryMergedCycle() {
        RecoveryCoordinator s = serviceWithInterval(1);
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
        assertThat(s.dueForMidRunPreserve(true)).isTrue();
    }
}
