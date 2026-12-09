package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleContextData;

/**
 * T4-MF: decides which roles run in a cycle, in what order, and when the cycle ends. The loop runs one strategy;
 * {@link AdaptiveExecutionStrategy} is the default, and another is a bean of this type in its place.
 *
 * <p>A strategy chooses; it does not run a role itself. Every role it picks goes through
 * {@link ExecutionEngine#run}, so the checks there hold whichever strategy chose.
 */
public interface ExecutionStrategy {

    /** One cycle: the roles to run are taken from {@code roles.agents()} and run with {@code roles.run}. */
    CycleContextData runCycle(CycleContextData context, ExecutionEngine roles);
}
