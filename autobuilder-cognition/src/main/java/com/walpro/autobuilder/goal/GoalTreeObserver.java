package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;

import java.util.Collection;

/** Told the goal tree as it stands, each time the planner records a goal's creation or status change. */
public interface GoalTreeObserver {

    void observe(Collection<? extends GoalView> goals, String rootId);
}
