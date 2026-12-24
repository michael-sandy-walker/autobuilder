package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

import java.util.Set;

/**
 * T4-MF: decides which capabilities are used in a cycle, in what order, and when the cycle ends. The loop runs one
 * strategy; {@link AdaptiveExecutionStrategy} is the default, and another is a bean of this type in its place,
 * with its own {@link Continuation}.
 *
 * <p>A strategy proposes and does nothing itself: it reads the cycle through a {@link StrategyView} and answers with a
 * {@link Step}, which the {@link ExecutionEngine} has carried out.
 */
public interface ExecutionStrategy {

    /** The signals a cycle starts with, given what the last one left; as they are when nothing is to be added. */
    default Signals startCycle(StrategyView cycle) {
        return cycle.signals();
    }

    /** @param capabilities the names a step may use */
    CyclePlan begin(StrategyView cycle, Set<String> capabilities);

    /**
     * The end of every cycle, once its effects are applied: the signals the strategy carries to the next one. A strategy
     * that carries nothing leaves them as they are.
     *
     * @param ran whether the cycle ran at all; false for one a pause or already met criteria ended before any step
     */
    default Signals endCycle(StrategyView cycle, boolean ran) {
        return cycle.signals();
    }
}
