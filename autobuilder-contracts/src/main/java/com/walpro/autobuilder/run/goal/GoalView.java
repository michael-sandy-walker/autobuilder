package com.walpro.autobuilder.run.goal;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A goal as its readers see it: every field, nothing to change it with. The metadata map and the subgoal list are
 * typed so that a reader cannot put into them; a goal changes only through {@code GoalCommands}, after the kernel
 * admits the change (T4-MD steps 1 and 2).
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

    /** {@code goal} as it reads with {@code description} in place of its wording; nothing changes the goal. */
    static GoalView withDescription(GoalView goal, String description) {
        return new RevisedGoal(goal, description, goal.getParentId(), goal.getMetadata());
    }

    /**
     * {@code goal} as it would read after a change to its wording, parent and metadata -- what a proposal shows the
     * kernel before anything is applied.
     */
    static GoalView revised(GoalView goal, String description, String parentId, Map<String, ?> metadata) {
        return new RevisedGoal(goal, description, parentId, java.util.Collections.unmodifiableMap(new java.util.HashMap<>(metadata)));
    }
}
