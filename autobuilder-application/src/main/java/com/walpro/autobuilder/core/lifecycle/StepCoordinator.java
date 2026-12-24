package com.walpro.autobuilder.core.lifecycle;

import com.walpro.autobuilder.run.CycleContextData;

/**
 * Carries out one kind of step of a cycle: asks the capability, does what belongs around it, and applies what it answers.
 * Which step comes when is the strategy's.
 */
public interface StepCoordinator {

    /** The capability it asks, by its name in the catalogue. */
    String capability();

    CycleContextData carryOut(CycleContextData context);
}
