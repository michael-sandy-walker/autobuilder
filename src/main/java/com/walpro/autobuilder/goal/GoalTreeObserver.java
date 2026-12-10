package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;

import java.util.Collection;

/** Told the goal tree as it stands, each time the planner records a goal's creation or status change. */
public interface GoalTreeObserver {

    void observe(Collection<GoalEntity> goals, String rootId);
}
