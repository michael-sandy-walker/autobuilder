package com.walpro.autobuilder.run.goal;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A goal as its readers see it: every field, nothing to change it with. The metadata map and the subgoal list are
 * typed so that a reader cannot put into them; a goal changes only through the planner's write entry points (T4-MD
 * step 1; after step 2, through the kernel's admission).
 */
public interface GoalView {

    String getId();

    String getDescription();

    String getRole();

    GoalType getType();

    String getParentId();

    GoalStatus getStatus();

    Instant getCreated();

    Instant getCompleted();

    Instant getGivenUp();

    String getResolution();

    GoalKind getKind();

    Map<String, ?> getMetadata();

    List<? extends GoalView> getSubGoals();

    int getMergeCount();
}
