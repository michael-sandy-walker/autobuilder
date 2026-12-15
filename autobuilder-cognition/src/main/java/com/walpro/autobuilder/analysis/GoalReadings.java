package com.walpro.autobuilder.analysis;

import com.walpro.autobuilder.run.goal.InputEvent;
import com.walpro.autobuilder.run.goal.GoalEntity;

import java.util.List;

/**
 * What the analysis checks read of the goal tree. The goal planner implements it; analysis sits below the goal
 * package and reaches the planner only through this.
 */
public interface GoalReadings {

    /** The input decision a goal works out (a merge conflict the operator decided), or null when it answers none. */
    InputEvent decidedInput(String goalId);

    /** What the project must do, as the lines written for every input. */
    List<String> writtenRequirementLines();

    List<GoalEntity> getRemainingGoals();

    List<GoalEntity> getCompletedGoals();

    boolean isOpenStructuralRepairLeaf(String goalId);
}
