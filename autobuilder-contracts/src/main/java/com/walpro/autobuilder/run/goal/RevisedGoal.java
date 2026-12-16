package com.walpro.autobuilder.run.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A goal read with another definition (wording, parent, criteria, origin, planning); the rest reads through. */
record RevisedGoal(GoalView goal, String description, String parentId, List<String> acceptanceCriteria,
                   SubgoalOrigin origin, GoalPlanning planning) implements GoalView {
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
    @Override public Map<String, ?> getMetadata() { return goal.getMetadata(); }
    @Override public List<String> getAcceptanceCriteria() { return acceptanceCriteria; }
    @Override public SubgoalOrigin getOrigin() { return origin; }
    @Override public GoalPlanning getPlanning() { return planning; }
    @Override public List<? extends GoalView> getSubGoals() { return goal.getSubGoals(); }
    @Override public int getMergeCount() { return goal.getMergeCount(); }
}
