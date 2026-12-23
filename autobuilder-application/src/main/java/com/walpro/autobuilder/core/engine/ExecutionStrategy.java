package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.CycleContextData;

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

    /**
     * The end of every cycle, once its effects are applied: the strategy brings what it carries to the next cycle up to
     * date. A strategy that carries nothing leaves the context as it is.
     *
     * @param ran whether the cycle ran at all; false for one a pause or already met criteria ended before any role
     */
    default CycleContextData endCycle(CycleContextData context, boolean ran) {
        return context;
    }
}
