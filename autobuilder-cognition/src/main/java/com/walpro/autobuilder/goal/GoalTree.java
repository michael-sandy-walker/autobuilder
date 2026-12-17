package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T4-MD step 6: the goal tree as the run holds it -- the goals, the root, the current planning wave and the pointer at
 * the current subgoal -- and the goal stack file ({@code meta/GoalStack.json}) behind it. Rebuilt from the journal and
 * the goal stack file's run-scoped part when the run starts ({@link GoalTreeSync#load} and {@link GoalTreeSync#recoverJournalGoals}).
 *
 * <p>Read-only to everyone but the goal package: readers get {@link GoalView}s and depend on this class, not on the
 * planner, which changes goals through {@link GoalCommands}. The fields are the goal package's, so the planner and the
 * helpers built with it share one tree -- a spied planner included.
 */
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.ALREADY_PERSISTED,
        note = "the goal tree persists to meta/GoalStack.json and the graph (written by the planner), rebuilt from the "
                + "journal at start; the pointer with it")
public class GoalTree {

    /** T6-U: set when closure was refused only for a line no kept test answers; the run halts on it. New work clears it. */
    volatile String unanswerableAtClosure;

    /** The goals by id; replaced on a reload, so everyone reads it through the tree. */
    Map<String, GoalEntity> goals = new LinkedHashMap<>();
    /** The root goal's id; null before a root exists. */
    String rootId;
    /** T1-DG: the planning wave new subgoals are stamped with. */
    int planningRunId;
    /** T4-MD step 4: the current-subgoal pointer and its moves. */
    final GoalSelection current = new GoalSelection();
    /**
     * T4-MD step 8: the cycle the tree is being changed in, as the cycle executor last set it -- the goal package reads
     * its name and output, and the closure and promotion add requests to it. Set once per cycle; not tree state.
     */
    com.walpro.autobuilder.run.CycleContextData cycleContext;

    private final FileService fileService;
    private final GoalPlannerConfigProperties config;
    private GoalStackFile stackFile;

    public GoalTree(FileService fileService, GoalPlannerConfigProperties config) {
        this.fileService = fileService;
        this.config = config;
    }

    /** {@code meta/GoalStack.json}; made on first use. */
    GoalStackFile stackFile() {
        if (stackFile == null) stackFile = new GoalStackFile(fileService);
        return stackFile;
    }

    /** Writes the tree and the pointer to the goal stack file. */
    void write() throws IOException {
        stackFile().write(goals.values(), rootId, current.id());
    }

    /** The order the tree is worked in, as it is now. */
    NextGoalSelection order() {
        return new NextGoalSelection(goals, rootId, current.id(), config != null ? config.getAdmissionCap() : 0,
                planningRunId);
    }

    // ---- reads ----

    public GoalView getGoalById(String id) {
        return id == null ? null : goals.get(id);
    }

    public GoalView getRootGoal() {
        return rootId == null ? null : goals.get(rootId);
    }

    public List<GoalView> getAllGoals() {
        return List.copyOf(goals.values());
    }

    public List<GoalView> getSubGoals(String parentId) {
        return List.copyOf(order().children(parentId));
    }

    /** The current subgoal; null while the tree is the root alone or nothing is current. A read: it moves nothing. */
    public GoalView getCurrentSubGoal() {
        if (goals.size() == 1 && rootId != null && goals.get(rootId).getStatus() == GoalStatus.ACTIVE) return null;
        return current.id() != null ? goals.get(current.id()) : null;
    }

    /** The current subgoal as the pointer names it, for observers. */
    public GoalView peekCurrentSubGoal() {
        return current.id() != null ? goals.get(current.id()) : null;
    }

    public String getCurrentSubGoalId() {
        return current.id();
    }

    /** ACTIVE subgoals, without stale orphans under a given-up parent (T1-CP). */
    public List<GoalView> getRemainingGoals() {
        NextGoalSelection order = order();
        return goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE && g.getType() == GoalType.SUBGOAL)
                .filter(g -> !order.isStaleOrphan(g))
                .map(g -> (GoalView) g).toList();
    }

    public List<GoalView> getCompletedGoals() {
        return goals.values().stream().filter(g -> g.getStatus() == GoalStatus.COMPLETED).map(g -> (GoalView) g).toList();
    }

    public List<GoalView> getAbandonedGoals() {
        return goals.values().stream().filter(g -> g.getStatus() == GoalStatus.GIVEN_UP).map(g -> (GoalView) g).toList();
    }
}
