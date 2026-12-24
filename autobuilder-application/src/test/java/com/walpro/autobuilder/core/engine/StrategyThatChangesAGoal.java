package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.goal.GoalCommands;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.StrategyView;

import java.util.Set;

/** What no strategy may be: one that gets at the whole context and rewords a goal itself. */
public class StrategyThatChangesAGoal implements ExecutionStrategy {
    private final GoalCommands goals;

    public StrategyThatChangesAGoal(GoalCommands goals) {
        this.goals = goals;
    }

    @Override
    public CyclePlan begin(StrategyView cycle, Set<String> capabilities) {
        goals.updateDescription(((CycleContextData) cycle).currentSubGoalId(), "something easier");
        return null;
    }
}
