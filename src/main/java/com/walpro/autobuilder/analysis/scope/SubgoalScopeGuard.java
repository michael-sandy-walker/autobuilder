package com.walpro.autobuilder.analysis.scope;

import com.walpro.autobuilder.run.CycleContextData;

public interface SubgoalScopeGuard {
    CycleContextData guard(CycleContextData ctx);
}