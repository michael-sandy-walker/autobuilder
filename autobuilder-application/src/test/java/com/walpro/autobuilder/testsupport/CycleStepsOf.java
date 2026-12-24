package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.engine.ExecutionEngine;
import com.walpro.autobuilder.core.engine.ExecutionStrategy;
import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.lifecycle.StepCoordinator;

import java.util.List;

/** A cycle's steps driven by the real engine, for tests that bring their own coordinators and strategy. */
public final class CycleStepsOf {
    private CycleStepsOf() {}

    public static CycleSteps strategy(List<? extends StepCoordinator> coordinators, ExecutionStrategy strategy,
                                      ExecutionEligibilityExplainer eligibility) {
        return new CycleSteps(coordinators, new ExecutionEngine(strategy), eligibility, null, null);
    }
}
