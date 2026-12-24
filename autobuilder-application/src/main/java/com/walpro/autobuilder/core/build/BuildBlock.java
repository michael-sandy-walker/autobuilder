package com.walpro.autobuilder.core.build;

import com.walpro.autobuilder.run.StrategyView;

/** T1-DT: while the build is broken, only work that repairs it may go on. This says so; it changes nothing. */
public interface BuildBlock {

    /** Whether the build is broken, in this cycle or by the one before that was rolled back. */
    boolean isActive(StrategyView cycle);

    /** Whether {@code role} may work while the build is broken. */
    boolean isEligible(String role, StrategyView cycle);
}
