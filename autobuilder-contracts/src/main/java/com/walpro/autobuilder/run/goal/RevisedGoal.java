package com.walpro.autobuilder.run.goal;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A goal read with another wording, parent and metadata; everything else reads through to the goal. */
record RevisedGoal(GoalView goal, String description, String parentId, Map<String, ?> metadata) implements GoalView {
    @Override public String getId() { return goal.getId(); }
    @Override public String getDescription() { return description; }
    @Override public String getRole() { return goal.getRole(); }
    @Override public GoalType getType() { return goal.getType(); }
    @Override public String getParentId() { return parentId; }
    @Override public GoalStatus getStatus() { return goal.getStatus(); }
    @Override public Instant getCreated() { return goal.getCreated(); }
    @Override public Instant getCompleted() { return goal.getCompleted(); }
    @Override public Instant getGivenUp() { return goal.getGivenUp(); }
    @Override public String getResolution() { return goal.getResolution(); }
    @Override public GoalKind getKind() { return goal.getKind(); }
    @Override public Map<String, ?> getMetadata() { return metadata; }
    @Override public List<? extends GoalView> getSubGoals() { return goal.getSubGoals(); }
    @Override public int getMergeCount() { return goal.getMergeCount(); }
}
