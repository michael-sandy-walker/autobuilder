package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.CycleContextData;

@FunctionalInterface
public interface PlanningCallback {
    int planInto(CycleContextData ctx, String parentGoalId);
}