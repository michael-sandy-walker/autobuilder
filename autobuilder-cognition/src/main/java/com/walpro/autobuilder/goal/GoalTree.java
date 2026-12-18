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

    /**
     * The logger name the goal package logs under: the planner's, which the code had before T4-MD moved it out, so run
     * analysis and the watches find the same lines.
     */
    public static final String LOG_NAME = "com.walpro.autobuilder.goal.GoalPlannerService";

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

    /** The cycle the tree is changed in; set by the cycle executor once per cycle (see {@link #cycleContext}). */
    public void setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData ctx) {
        cycleContext = ctx;
    }

    public com.walpro.autobuilder.run.CycleContextData getCurrentCycleContext() {
        return cycleContext;
    }

    // ---- a goal's working state and criteria evidence, read ----

    /** An integer counter in the goal's working state; 0 when absent. */
    public int getGoalMetadataInt(GoalView goal, String key) {
        return GoalWorkingState.count(goal, key);
    }

    /** As above, by id; 0 when the goal is unknown. */
    public int getGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalEntity(goalId);
        return goal != null ? GoalWorkingState.count(goal, key) : 0;
    }

    /** T4-CC: a string in the goal's working state; null when absent or the goal is unknown. */
    public String getGoalMetadataString(String goalId, String key) {
        GoalEntity goal = goalEntity(goalId);
        Object val = goal != null ? goal.getMetadata().get(key) : null;
        return val != null ? val.toString() : null;
    }

    /** T1-BG/T3-BI: the goal's criteria bank (the ledger's read). */
    public Map<Integer, Boolean> getCriteriaPassStatus(GoalView goal) {
        return CriteriaLedger.results(goal);
    }

    /** T3-BK: the goal's per-criterion fail streaks (the ledger's read). */
    public Map<Integer, Integer> getCriteriaFailStreak(GoalView goal) {
        return CriteriaLedger.failStreaks(goal);
    }

    /** T2-BW: the unmet criteria that earn retry budget (the ledger's rule), at least 1. */
    public int countUnmetCriteria(String subGoalId) {
        return CriteriaLedger.unmetForRetryBudget(goalEntity(subGoalId));
    }

    /** T3-BL: the goal declares criteria and every one is banked as met (the ledger's rule). */
    public boolean allCriteriaDefinedAndBanked(String goalId) {
        return CriteriaLedger.allBanked(goalEntity(goalId));
    }

    /** T3-BR: whether the goal declares any acceptance criteria. */
    public boolean hasAcceptanceCriteria(String goalId) {
        GoalEntity goal = goalEntity(goalId);
        return goal != null && goal.getAcceptanceCriteria() instanceof List<?> l && !l.isEmpty();
    }

    /** T2-EI: whether the subgoal is an EXTRA-origin augmentation, let go at closure (T4-MD D2: decided at definition). */
    public boolean isExtraOriginSubgoal(String goalId) {
        return isExtraOrigin(goalEntity(goalId));
    }

    /** T2-EI: true when the goal is an augmentation (EXTRA origin) rather than a top-level requirement. */
    static boolean isExtraOrigin(GoalView g) {
        return g != null && g.getOrigin() == com.walpro.autobuilder.run.goal.SubgoalOrigin.EXTRA;
    }

    /** T4-BZ-3 (I6): the subgoal-scoped open requests the goal keeps; empty if none. */
    public List<com.walpro.autobuilder.run.ChannelRequest> getSubgoalRequests(GoalView goal) {
        return GoalWorkingState.subgoalRequests(goal);
    }

    /**
     * T1-ET Part B: true iff the subtree under {@code goalId} holds no ACTIVE goal other than the goal itself; an
     * unknown goal is vacuously true.
     */
    public boolean hasNoActiveDescendants(String goalId) {
        if (goalId == null) return true;
        for (GoalEntity child : subGoalEntities(goalId)) {
            if (child.getStatus() == GoalStatus.ACTIVE) return false;
            if (!hasNoActiveDescendants(child.getId())) return false;
        }
        return true;
    }

    /**
     * T4-I: COMPLETED subgoals backed by a merge of their own or by fully verified banked criteria -- the convergence
     * measure the planner cannot reset by renaming or re-decomposing work.
     */
    public int countCompletedSubgoalsWithMerges() {
        return (int) goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL)
                .filter(g -> g.getStatus() == GoalStatus.COMPLETED)
                .filter(g -> GoalWorkingState.count(g, GoalWorkingState.MERGES) > 0
                        || ClosureEvaluator.criteriaMet(g, CriteriaLedger.results(g)))
                .count();
    }

    // ---- the goals themselves, for the goal package's writers ----

    GoalEntity goalEntity(String id) {
        return id != null ? goals.get(id) : null;
    }

    GoalEntity rootGoalEntity() {
        return rootId == null ? null : goals.get(rootId);
    }

    GoalEntity currentSubGoalEntity() {
        return (GoalEntity) getCurrentSubGoal();
    }

    List<GoalEntity> allGoalEntities() {
        return List.copyOf(goals.values());
    }

    List<GoalEntity> subGoalEntities(String parentId) {
        return order().children(parentId);
    }

    List<GoalEntity> remainingGoalEntities() {
        NextGoalSelection order = order();
        return goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE && g.getType() == GoalType.SUBGOAL)
                .filter(g -> !order.isStaleOrphan(g))
                .toList();
    }

    List<GoalEntity> completedGoalEntities() {
        return goals.values().stream().filter(g -> g.getStatus() == GoalStatus.COMPLETED).toList();
    }

    List<GoalEntity> abandonedGoalEntities() {
        return goals.values().stream().filter(g -> g.getStatus() == GoalStatus.GIVEN_UP).toList();
    }

    boolean isDescendantOf(GoalEntity g, String ancestorId) {
        String parent = g.getParentId();
        while (parent != null) {
            if (parent.equals(ancestorId)) return true;
            GoalEntity p = goals.get(parent);
            if (p == null) break;
            parent = p.getParentId();
        }
        return false;
    }

    // ---- reading a goal's criteria ----

    /** T2-EH: a goal's declared acceptance criteria as strings (empty when none). */
    static List<String> acceptanceCriteriaOf(GoalEntity g) {
        Object raw = g.getAcceptanceCriteria();
        if (!(raw instanceof List<?> l)) return List.of();
        List<String> out = new java.util.ArrayList<>(l.size());
        for (Object o : l) {
            if (o != null) out.add(o.toString());
        }
        return out;
    }

    /** A goal's acceptance criteria as stated, blank ones left out. */
    static List<String> criteriaTextOf(GoalEntity goal) {
        Object raw = goal.getAcceptanceCriteria();
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream()
                .filter(String.class::isInstance).map(String.class::cast)
                .filter(c -> !c.isBlank())
                .toList();
    }

    /** Whether a closure gate raised this goal as its work item. */
    static boolean raisedByClosureGate(GoalEntity g) {
        return com.walpro.autobuilder.run.build.BlockerTypes.originatingGate(g) != null;
    }
}
