package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

/** A strategy's choices for one cycle, made one at a time, each after seeing what the last one led to. */
public interface CyclePlan {

    /** @param deliberation the reading of the situation the cycle is worked under; the capabilities are told of it */
    record Opening(Signals signals, DeliberationResult deliberation) {}

    /** What holds from the start of the cycle, before the first step. */
    Opening opening();

    /** The next step, given the cycle as it stands now. */
    Step next(StrategyView cycle);

    /** The strategy's signals after a step; those the step itself left are in {@code after}. */
    default Signals observe(String capability, StrategyView before, StrategyView after) {
        return after.signals();
    }
}
