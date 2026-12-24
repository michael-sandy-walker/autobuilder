package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

import java.util.Set;

/** A cycle in work, as the engine drives it: it can be looked at, and steps can be taken in it. */
public interface Cycle {

    /** How it stands now. */
    StrategyView view();

    /** The names of what can be used in it. */
    Set<String> capabilities();

    void open(CyclePlan.Opening opening);

    /** Raises the work that must exist before a strategy chooses, whichever strategy that is. */
    void prepare();

    /** Uses the capability, everything around it included; {@link #view} then shows what came of it. */
    void use(String capability);

    void carry(Signals signals);
}
