package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.engine.SignalAging;
import com.walpro.autobuilder.core.lifecycle.SignalLifetimeTracker;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/** The adaptive strategy's end of a cycle, for tests that build the loop by hand. */
public final class SignalAgings {
    private SignalAgings() {}

    public static SignalAging plain() {
        return with(mock(BehaviourLogger.class));
    }

    public static SignalAging with(BehaviourLogger logger) {
        return new SignalAging(new SignalLifetimeTracker(), mock(SymbolGroundingService.class), logger);
    }

    /** Mocked steps that end their cycles as the adaptive strategy does. */
    public static void endCyclesOf(CycleSteps steps, SignalAging aging) {
        var strategy = new AdaptiveExecutionStrategy(null, null, null, aging);
        lenient().when(steps.endCycle(any(), anyBoolean()))
                .thenAnswer(call -> call.<CycleContextData>getArgument(0)
                        .with(strategy.endCycle(call.getArgument(0), call.getArgument(1))));
    }
}
