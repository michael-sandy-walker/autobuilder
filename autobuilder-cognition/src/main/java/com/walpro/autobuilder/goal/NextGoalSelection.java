package com.walpro.autobuilder.goal;

import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * Chooses the goal the loop works on next. It reads the goal tree as it is when created and changes nothing; the
 * caller moves its pointer. Children are taken in creation order, and the admission cap (T2-EI) holds back the
 * newest active leaves beyond the cap so no agent works them.
 */
@Slf4j
public final class NextGoalSelection {

    private final Map<String, GoalEntity> goals;
    private final String rootId;
    private final String currentId;
    private final int admissionCap;
    private final int planningRunId;
    private Set<String> held;

    /**
     * @param admissionCap  how many active leaves may be worked at once; 0 disables the cap
     * @param planningRunId the current planning run, which decides whether a goal under a given-up parent is stale
     */
    public NextGoalSelection(Map<String, GoalEntity> goals, String rootId, String currentId, int admissionCap,
                             int planningRunId) {
        this.goals = goals;
        this.rootId = rootId;
        this.currentId = currentId;
        this.admissionCap = admissionCap;
        this.planningRunId = planningRunId;
    }

    /** The goal of that id in the tree read, or null. */
    public GoalEntity goal(String goalId) {
        return goalId == null ? null : goals.get(goalId);
    }

    /** Whether {@code goalId} names an ACTIVE goal of the tree read. */
    public boolean isActive(String goalId) {
        GoalEntity g = goal(goalId);
        return g != null && g.getStatus() == GoalStatus.ACTIVE;
    }

    /** The first active leaf under the root, as {@link #firstActiveLeaf(String)}; null without a root. */
    public String firstActiveLeaf() {
        return firstActiveLeaf(rootId);
    }

    /** The subgoals of a goal, in creation order. */
    public List<GoalEntity> children(String parentId) {
        return goals.values().stream()
                .filter(g -> Objects.equals(g.getParentId(), parentId) && g.getType() == GoalType.SUBGOAL)
                .sorted(Comparator.comparing(GoalEntity::getCreated, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    /** The first active leaf under {@code parentId}, depth first, that the admission cap does not hold; or null. */
    public String firstActiveLeaf(String parentId) {
        if (parentId == null || !goals.containsKey(parentId)) return null;
        for (GoalEntity child : children(parentId)) {
            if (child.getStatus() != GoalStatus.ACTIVE) continue;
            String deeper = firstActiveLeaf(child.getId());
            if (deeper != null) return deeper;
            if (!heldByAdmission().contains(child.getId())) return child.getId();
        }
        return null;
    }

    /**
     * What follows {@code fromId} once it is finished: walking up from it, a parent below the root with no active
     * child left (the parent then needs its own completion decision), or the next active sibling's first leaf.
     * Null when nothing follows below the root.
     */
    public String nextAfter(String fromId) {
        String childId = fromId;
        while (childId != null) {
            String parentId = goals.containsKey(childId) ? goals.get(childId).getParentId() : null;
            if (parentId == null) break;
            GoalEntity parent = goals.get(parentId);
            if (parent != null && !parentId.equals(rootId)) {
                List<GoalEntity> siblings = children(parentId);
                if (parent.getStatus() == GoalStatus.ACTIVE
                        && siblings.stream().noneMatch(c -> c.getStatus() == GoalStatus.ACTIVE)) {
                    return parent.getId();
                }
                boolean passed = false;
                for (GoalEntity sibling : siblings) {
                    if (sibling.getId().equals(childId)) {
                        passed = true;
                        continue;
                    }
                    if (passed && sibling.getStatus() == GoalStatus.ACTIVE) {
                        String leaf = firstActiveLeaf(sibling.getId());
                        if (leaf != null) return leaf;
                        if (!heldByAdmission().contains(sibling.getId())) return sibling.getId();
                    }
                }
            }
            childId = parentId;
        }
        return null;
    }

    /**
     * What happens after a goal is finished.
     *
     * @param next      the goal that follows it, or null
     * @param planUnder when nothing follows, the parent the planner should fill first, or null
     */
    public record AfterFinished(String next, String planUnder) {}

    /**
     * After {@code finishedId}: what follows it, or else its parent to plan under, provided every branch above it has
     * no active goal left and none of those branches was re-planned before (a branch is re-planned once).
     */
    public AfterFinished afterFinished(String finishedId) {
        String next = nextAfter(finishedId);
        if (next != null) return new AfterFinished(next, null);
        GoalEntity finished = goals.get(finishedId);
        String parentId = finished == null ? null : finished.getParentId();
        return new AfterFinished(null, parentId != null && mayPlanUnder(parentId) ? parentId : null);
    }

    private boolean mayPlanUnder(String parentId) {
        while (parentId != null) {
            GoalEntity parent = goals.get(parentId);
            if (parent == null) break;
            if (children(parentId).stream().anyMatch(child -> child.getStatus() == GoalStatus.ACTIVE)) return false;
            if (Boolean.TRUE.equals(parent.getMetadata().get(GoalWorkingState.PLANNED_ONCE))) return false;
            if (parentId.equals(rootId)) return true;
            parentId = parent.getParentId();
        }
        return true;
    }

    /**
     * T2-EI: the active leaves the admission cap holds back. They keep their ACTIVE status, so they still block root
     * completion, but are not selected. The current subgoal is always admitted, then the oldest leaves fill the cap.
     */
    public Set<String> heldByAdmission() {
        if (held != null) return held;
        held = Set.of();
        if (admissionCap <= 0) return held;
        List<GoalEntity> leaves = goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .filter(g -> !isStaleOrphan(g))
                .filter(g -> children(g.getId()).stream().noneMatch(c -> c.getStatus() == GoalStatus.ACTIVE))
                .sorted(Comparator.comparing(GoalEntity::getCreated, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        if (leaves.size() <= admissionCap) return held;

        Set<String> admitted = new LinkedHashSet<>();
        if (currentId != null && leaves.stream().anyMatch(g -> g.getId().equals(currentId))) admitted.add(currentId);
        for (GoalEntity g : leaves) {
            if (admitted.size() >= admissionCap) break;
            admitted.add(g.getId());
        }
        Set<String> holding = new HashSet<>();
        for (GoalEntity g : leaves) {
            if (!admitted.contains(g.getId())) holding.add(g.getId());
        }
        log.info("T2-EI admission queue: {} active leaf(s), cap {} — holding {} (admitted {})",
                leaves.size(), admissionCap, holding.size(), admitted.size());
        held = Set.copyOf(holding);
        return held;
    }

    /**
     * T1-CP: an active subgoal under a given-up parent that an earlier planning run created. It is left over from
     * the parent's failed work, unlike replacements nested under that parent in the current run.
     */
    public boolean isStaleOrphan(GoalEntity goal) {
        String parentId = goal.getParentId();
        if (parentId == null || parentId.equals(rootId)) return false;
        GoalEntity parent = goals.get(parentId);
        if (parent == null || parent.getStatus() != GoalStatus.GIVEN_UP) return false;
        Object run = goal.getMetadata().get(GoalWorkingState.PLANNING_RUN);
        return !(run instanceof Number n && n.intValue() == planningRunId);
    }
}
