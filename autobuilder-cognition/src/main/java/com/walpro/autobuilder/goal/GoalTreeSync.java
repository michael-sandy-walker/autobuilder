package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.graph.goal.GoalGraphState;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalTransition;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * T4-MD step 8: the goal tree's records kept in step -- loading it at the start (the goal stack file, else the graph),
 * the journal's goals imported and recovered into it, the graph mirror, and a rewind to a checkpoint. It changes goals
 * only as the journal or the checkpoint already committed them; deciding is everyone else's.
 */
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the goals a journal recovery changed, held only until it has written them to the graph")
public class GoalTreeSync {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalPlannerService.class);

    private final GoalLifecycleCommands journalGoals;
    private final GoalTree tree;
    private final GoalSelection current;
    private final GoalCommands commands;
    private final GoalGraphService goalGraphService;
    private final GoalPlannerConfigProperties goalPlannerConfig;

    public GoalTreeSync(GoalLifecycleCommands journalGoals, GoalTree tree, GoalCommands commands,
                        GoalGraphService goalGraphService, GoalPlannerConfigProperties goalPlannerConfig) {
        this.journalGoals = journalGoals;
        this.tree = tree;
        this.current = tree.current;
        this.commands = commands;
        this.goalGraphService = goalGraphService;
        this.goalPlannerConfig = goalPlannerConfig;
    }

    /**
     * T4-MJ: the goal tree loads from the planner's own record (GoalStack: order, pointer, working state); the journal
     * then puts every goal it holds as committed at the first cycle boundary. The graph is history and a view, read
     * only for a project whose GoalStack is gone -- as the input ledger does (T4-EG).
     */
    @PostConstruct
    public void load() throws IOException {
        var stored = tree.stackFile().read();
        if (stored.isPresent() && stored.get().root() != null) {
            GoalEntity root = stored.get().root();
            tree.goals = new LinkedHashMap<>();
            flattenRecursive(root, null); // fills goalMap and sets parentIds
            tree.rootId = root.getId();
            String loaded = stored.get().currentSubGoalId();
            if (tree.order().isActive(loaded)) current.point(loaded);
        } else {
            loadFromGraphWhenTheGoalStackIsGone();
        }

        // Ensure attempt lineage exists for root + current scope (idempotent)
        if (tree.rootId != null) {
            commands.ensureAttemptIdsFor(tree.rootId);
        }
        if (current.id() != null) {
            commands.ensureAttemptIdsFor(current.id());
        }

        // T2-BW: advance planning run ID so this session's GIVEN_UP goals are tracked separately
        // from those in previous runs loaded from the graph.
        initPlanningRunId();

        // T4-MJ: a goal stored under the counters' earlier names keeps its counts.
        for (GoalEntity goal : tree.goals.values()) {
            if (goal.getMetadata() == null) continue;
            boolean renamed = false;
            for (var key : COUNTER_KEYS_BEFORE_2026_12_09.entrySet()) {
                if (!goal.getMetadata().containsKey(key.getKey())) continue;
                goal.getMetadata().putIfAbsent(key.getValue(), goal.getMetadata().remove(key.getKey()));
                renamed = true;
            }
            if (renamed) goalGraphService.save(goal);
        }

        // T4-EC slice 1: a root that predates the input ledger gets its seed entry from its text.
        GoalEntity loadedRoot = tree.goals.get(tree.rootId);
        if (loadedRoot != null) commands.purpose().ensureFor(loadedRoot.getDescription());

        commands.persist();

        if (goalPlannerConfig.isMigrateToGraph()) {
            migrateToGraph();
        }

        logGoalTree();
    }

    private void flattenRecursive(GoalEntity node, String parentId) {
        node.setParentId(parentId);
        tree.goals.put(node.getId(), node);
        for (GoalEntity child : node.getSubGoals()) {
            flattenRecursive(child, node.getId());
        }
    }

    private void initPlanningRunId() {
        if (tree.rootId == null) return;
        GoalEntity root = tree.goals.get(tree.rootId);
        if (root == null) return;
        tree.planningRunId = GoalWorkingState.count(root, GoalWorkingState.PLANNING_RUN);
        log.info("planningRunId loaded from root metadata: {}", tree.planningRunId);
    }

    /**
     * T4-MJ: the names these counters were stored under before 2026-12-09, read once on load. The first claimed a
     * reset it never had; the others were legal words for planning counts.
     */
    private static final Map<String, String> COUNTER_KEYS_BEFORE_2026_12_09 = Map.of(
            "consecutiveSuppressedEvictions", GoalWorkingState.POSTPONED_GIVE_UPS,
            "rehabilitationVotes", GoalWorkingState.REPROPOSALS,
            "rehabilitationVoteLastCycle", GoalWorkingState.LAST_REPROPOSED_CYCLE,
            "rehabilitationCount", GoalWorkingState.REACTIVATIONS);

    private final Set<String> pendingGoalGraphProjections = new HashSet<>();

    /**
     * T4-MJ: the journal is the source of every goal it holds; a goal it does not hold yet -- an older project's, the
     * first time its journal opens -- is imported once. A goal the journal already holds is never written back from
     * here: a view behind the journal (an interrupted projection) would overwrite the committed definition.
     */
    public synchronized void importGoalsTheJournalLacks() throws IOException {
        var held = new HashMap<String, GoalLifecycleCommands.CommittedGoal>();
        for (var committed : journalGoals.committedGoals(tree.goals.values())) held.put(committed.source(), committed);
        // A goal the journal recorded before it held planning (envelope schema 1) takes the view's planning once.
        var lacking = tree.goals.values().stream().filter(goal -> !held.containsKey(goal.getId())
                || held.get(goal.getId()).planning().equals(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE)
                && !goal.getPlanning().equals(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE)).toList();
        if (!lacking.isEmpty()) journalGoals.define(lacking);
    }

    /**
     * Repairs the graph and GoalStack view from the journal after a committed decision or an interrupted projection:
     * each goal's wording, declared criteria, kind, parent and status are the journal's (T4-MJ).
     */
    public synchronized void recoverJournalGoals() throws IOException {
        var goals = journalGoals.committedGoals(tree.goals.values());
        if (goals.isEmpty()) return;

        boolean restoredActiveWork = false;
        for (var published : goals) {
            if (published.root()) tree.rootId = published.source();
            GoalEntity goal = tree.goals.get(published.source());
            if (published.status() == GoalStatus.ACTIVE && !published.root()
                    && (goal == null || goal.getStatus() != GoalStatus.ACTIVE)) restoredActiveWork = true;
            if (goal == null) {
                var type = published.root() ? GoalType.GOAL : GoalType.SUBGOAL;
                goal = new GoalEntity(published.source(), published.description(), "planner", type, published.parent());
                tree.goals.put(published.source(), goal);
                pendingGoalGraphProjections.add(published.source());
            }
            if (GoalEntityMapping.applyCommittedDefinition(goal, published)) pendingGoalGraphProjections.add(published.source());
            if (moveUnderCommittedParent(goal, published.parent())) pendingGoalGraphProjections.add(published.source());
            if (GoalEntityMapping.applyCommittedStatus(goal, published)) pendingGoalGraphProjections.add(published.source());
        }

        boolean changed = !pendingGoalGraphProjections.isEmpty();
        for (String id : pendingGoalGraphProjections) goalGraphService.save(tree.goals.get(id));
        for (String id : pendingGoalGraphProjections) {
            String parent = tree.goals.get(id).getParentId();
            if (parent != null) goalGraphService.setParent(id, parent);
        }
        if (current.id() == null ? restoredActiveWork : !tree.order().isActive(current.id())) {
            String to = tree.goals.get(tree.rootId).getStatus() == GoalStatus.ACTIVE ? current.toFirstActiveLeaf(tree.order()) : null;
            if (to == null) current.point(null);
            if (to != null) commands.ensureAttemptIdsFor(to);
            commands.persistPointersToGraph();
            changed = true;
        }
        if (changed) commands.persist();
        pendingGoalGraphProjections.clear();
    }

    /** T4-MJ: puts the goal under the parent the journal records; whether it moved. */
    private boolean moveUnderCommittedParent(GoalEntity goal, String parentId) {
        if (parentId == null || parentId.equals(goal.getParentId()) || !tree.goals.containsKey(parentId)) return false;
        GoalEntity previous = goal.getParentId() == null ? null : tree.goals.get(goal.getParentId());
        if (previous != null) previous.getSubGoals().removeIf(child -> child.getId().equals(goal.getId()));
        GoalEntity parent = tree.goals.get(parentId);
        if (parent.getSubGoals().stream().noneMatch(child -> child.getId().equals(goal.getId()))) parent.getSubGoals().add(goal);
        goal.setParentId(parentId);
        return true;
    }

    public void migrateToGraph() {
        log.info("Migrating goals from JSON to Neo4j...");
        int migrated = 0;
        for (GoalEntity g : tree.goals.values()) {
            try {
                goalGraphService.save(g);
                if (g.getParentId() != null && !g.getParentId().isBlank()) {
                    goalGraphService.setParent(g.getId(), g.getParentId());
                }
                migrated++;
            } catch (Exception e) {
                log.error("Failed to migrate goal: {}", g.getId(), e);
            }
        }
        commands.persistPointersToGraph();
        log.info("Migration completed. {} goals written to graph database.", migrated);
    }

    /**
     * T4-DQ blocker 1: put the goal tree back the way it was at a fold cut point.
     *
     * <p>Two things move, and they are different. STATUS comes back from the fold — the log
     * remembers what each goal was before it was overwritten, which is precisely what mutating in
     * place destroyed. EXISTENCE is the other half and the easier one to miss: a goal the planner
     * thought of after the cut point had not been thought of yet in the restored state, so it is
     * rewound OUT — recorded as {@link GoalTransition.Kind#REMOVED} in the log and tombstoned in
     * the graph rather than deleted, because the history stays append-only and the graph browser
     * should still be able to see that the goal was once planned.
     *
     * <p>The rewind's own writes are themselves appended, tagged {@link GoalTransition.Kind#REWOUND}
     * so the log distinguishes "the loop decided this" from "a rewind put this back". Nothing here
     * rewrites an earlier line.
     *
     * @param statuses         the fold's status per goal at the cut point
     * @param existing         the goals that existed at the cut point
     * @param restoredSubGoalId the pointer as of the checkpoint, re-resolved if it is no longer valid
     * @return how many goals were restored, and how many were rewound out
     */
    public synchronized RewindResult restoreGoalStateAsOf(Map<String, GoalStatus> statuses,
                                                          java.util.Set<String> existing,
                                                          String restoredSubGoalId) {
        return restoreGoalStateAsOf(statuses, existing, restoredSubGoalId, null);
    }

    /**
     * T4-DQ follow-up: the same restore, also moving the ROOT to the one the checkpoint recorded.
     *
     * <p>Within a run the root never changes, so nothing needed to restore it. Across a lineage it
     * is a different goal, and the fold removes the live root because it is not among the goals
     * that existed at the cut — leaving the pointer aimed at a goal the map no longer holds. The
     * loop then threw {@code Parent goal not found: <live root>} on its first tick after a rewind
     * that had reported one divergence (2026-09-14). The checkpoint has always carried
     * {@code rootGoalId}; the restore simply never read it.
     */
    public synchronized RewindResult restoreGoalStateAsOf(Map<String, GoalStatus> statuses,
                                                          java.util.Set<String> existing,
                                                          String restoredSubGoalId,
                                                          String restoredRootGoalId) {
        int restored = 0;
        int removed = 0;
        java.util.List<String> toRemoveIds = new java.util.ArrayList<>();
        commands.rewindInProgress = true;
        try {
            java.util.List<String> toRemove = new java.util.ArrayList<>();
            for (String id : tree.goals.keySet()) {
                if (existing != null && !existing.isEmpty() && !existing.contains(id)) toRemove.add(id);
            }
            toRemoveIds.addAll(toRemove);
            for (String id : toRemove) {
                GoalEntity g = tree.goals.remove(id);
                if (g != null && commands.goalTransitionLog != null) {
                    commands.goalTransitionLog.append(id, g.getStatus() != null ? g.getStatus().name() : null,
                            g.getStatus() != null ? g.getStatus().name() : GoalStatus.ACTIVE.name(),
                            GoalTransition.Kind.REMOVED, currentCycleName(), "rewound out — planned after the cut point");
                }
                removed++;
            }
            if (!toRemove.isEmpty() && goalGraphService != null) {
                try {
                    goalGraphService.markRewoundOut(toRemove, currentCycleName());
                } catch (Exception e) {
                    log.warn("T4-DQ: could not tombstone {} rewound-out goals in the graph: {}",
                            toRemove.size(), e.getMessage());
                }
            }

            // A goal that existed at the cut point and has since been pruned from the live tree has
            // to come BACK, or the fold only ever shrinks: it can remove what was planned after the
            // checkpoint and is powerless over what was deleted after it. The transition log knows
            // such a goal existed but not what it said, so the text comes from the graph, which
            // keeps goal nodes rather than deleting them. Without this, a rewind — and especially a
            // cross-run one, where more has had time to be pruned — silently restores a smaller
            // tree than the one it claims to be returning to.
            // The set to resurrect is EXISTENCE, not status. `foldOver` adds every goal it sees to
            // `existing` but only records a status when the transition carries one, so a goal that
            // existed at the cut point and never changed status appears in one set and not the
            // other. Resurrecting over `statuses` alone therefore restored a strict subset while
            // removal was already gated on `existing` — the fold could delete a goal it was unable
            // to bring back. Seen on the first cross-lineage rewind (2026-09-14): tree restored,
            // 17 goals rewound out, 1 status restored, and the loop left with no current subgoal
            // at all. Union, so the two halves of the same fold agree.
            java.util.Set<String> toResurrect = new java.util.LinkedHashSet<>();
            if (existing != null) toResurrect.addAll(existing);
            if (statuses != null) toResurrect.addAll(statuses.keySet());

            int resurrected = 0;
            if (goalGraphService != null) {
                for (String id : toResurrect) {
                    if (tree.goals.containsKey(id)) continue;
                    try {
                        GoalEntity fromGraph = goalGraphService.findById(id).orElse(null);
                        if (fromGraph == null) continue;
                        tree.goals.put(id, fromGraph);
                        resurrected++;
                    } catch (Exception e) {
                        log.debug("T4-DQ: could not restore pruned goal {} from the graph: {}",
                                id, e.getMessage());
                    }
                }
                if (resurrected > 0) {
                    log.info("T4-DQ: restored {} goal(s) that existed at the cut point and had since "
                            + "been pruned from the live tree.", resurrected);
                }
            }

            if (statuses != null) {
                for (Map.Entry<String, GoalStatus> entry : statuses.entrySet()) {
                    GoalEntity g = tree.goals.get(entry.getKey());
                    if (g == null || entry.getValue() == null) continue;
                    GoalStatus before = g.getStatus();
                    if (before == entry.getValue()) continue;
                    GoalEntityMapping.applyRewoundStatus(g, entry.getValue());
                    if (commands.goalTransitionLog != null) {
                        commands.goalTransitionLog.append(g.getId(), before != null ? before.name() : null,
                                entry.getValue().name(), GoalTransition.Kind.REWOUND,
                                currentCycleName(), "rewound to the checkpoint's fold");
                    }
                    if (goalGraphService != null) {
                        try {
                            goalGraphService.save(g);
                        } catch (Exception e) {
                            log.debug("T4-DQ: graph save during rewind failed for {}: {}", g.getId(), e.getMessage());
                        }
                    }
                    restored++;
                }
            }

            // Move the root BEFORE resolving the leaf: firstActiveLeaf walks down from
            // rootGoalId, so a stale root would search a tree that is no longer there.
            if (restoredRootGoalId != null && tree.goals.containsKey(restoredRootGoalId)) {
                if (!restoredRootGoalId.equals(tree.rootId)) {
                    log.info("T4-DQ: root goal moved {} -> {} by the rewind (the checkpoint's own root).",
                            tree.rootId, restoredRootGoalId);
                }
                tree.rootId = restoredRootGoalId;
            } else if (restoredRootGoalId != null) {
                log.warn("T4-DQ: the checkpoint's root [{}] is not in the restored goal map — leaving "
                        + "the root at [{}] rather than pointing at a goal that is not there.",
                        restoredRootGoalId, tree.rootId);
            }

            if (tree.order().isActive(restoredSubGoalId)) current.point(restoredSubGoalId);
            else current.toFirstActiveLeaf(tree.order());
        } finally {
            commands.rewindInProgress = false;
        }

        commands.lastObservedStatus.clear();
        for (GoalEntity g : tree.goals.values()) commands.lastObservedStatus.put(g.getId(), g.getStatus());
        commands.persistPointersToGraph();
        commands.persist();
        log.info("T4-DQ: goal state rewound — {} statuses restored, {} goals rewound out, currentSubGoalId={}",
                restored, removed, current.id());
        return new RewindResult(restored, removed, current.id(), new java.util.HashSet<>(toRemoveIds));
    }

    /**
     * T4-KO: the same restore for a project whose goals the journal holds. The journal is brought back first (see
     * {@link GoalLifecycleCommands#restoreStatusesTo}), then the planner's own records from the fold, and last the
     * planner takes every status the journal now commits to -- the planner may be stricter than the journal, never
     * looser, so a goal the journal keeps open is open here too.
     */
    public synchronized RewindResult restoreGoalStateAt(long journalRevision, String point,
                                                        Map<String, GoalStatus> statuses,
                                                        java.util.Set<String> existing,
                                                        String restoredSubGoalId,
                                                        String restoredRootGoalId) throws IOException {
        int journalChanged = journalGoals.restoreStatusesTo(journalRevision, point);
        RewindResult planner = restoreGoalStateAsOf(statuses, existing, restoredSubGoalId, restoredRootGoalId);
        recoverJournalGoals();
        // The pointer is resolved again once the statuses are the journal's: the point's own subgoal, when it is open.
        GoalEntity wanted = restoredSubGoalId == null ? null : tree.goals.get(restoredSubGoalId);
        if (wanted != null && wanted.getStatus() == GoalStatus.ACTIVE && !restoredSubGoalId.equals(current.id())) {
            current.point(restoredSubGoalId);
            commands.persistPointersToGraph();
            commands.persist();
        }
        log.info("T4-KO: {} goal(s) restored in the journal to their status at revision {}", journalChanged, journalRevision);
        return new RewindResult(planner.statusesRestored(), planner.goalsRewoundOut(), current.id(),
                planner.rewoundOutIds());
    }

    /** What {@link #restoreGoalStateAsOf} did; {@code rewoundOutIds} are the goals planned after the point. */
    public record RewindResult(int statusesRestored, int goalsRewoundOut, String currentSubGoalId,
                               java.util.Set<String> rewoundOutIds) {
        public RewindResult {
            rewoundOutIds = rewoundOutIds == null ? java.util.Set.of() : java.util.Set.copyOf(rewoundOutIds);
        }

        public RewindResult(int statusesRestored, int goalsRewoundOut, String currentSubGoalId) {
            this(statusesRestored, goalsRewoundOut, currentSubGoalId, java.util.Set.of());
        }
    }

    private String currentCycleName() {
        return tree.cycleContext != null ? tree.cycleContext.cycleName() : null;
    }

    /** A project whose GoalStack is gone: its goals as the graph recorded them, written to a new GoalStack. */
    private void loadFromGraphWhenTheGoalStackIsGone() {
        try {
            List<GoalEntity> graphGoals = goalGraphService.findAll();
            if (graphGoals.isEmpty()) return;
            tree.goals = graphGoals.stream().collect(Collectors.toMap(
                    GoalEntity::getId, g -> g, (a, b) -> a, LinkedHashMap::new
            ));

            Optional<GoalGraphState> stateOpt = goalGraphService.getState();

            // --- ROOT GOAL ---
            String inferredRoot = graphGoals.stream()
                    .filter(g -> g.getType() == GoalType.GOAL)
                    .filter(g -> g.getParentId() == null || g.getParentId().isBlank())
                    .findFirst()
                    .map(GoalEntity::getId)
                    .orElse(null);

            tree.rootId = stateOpt
                    .map(GoalGraphState::rootGoalId)
                    .filter(tree.goals::containsKey)
                    .orElse(inferredRoot);

            // --- CURRENT SUBGOAL ---
            if (stateOpt.isPresent()) {
                // IMPORTANT: null means exhausted — preserve it
                String storedCurrent = stateOpt.get().currentSubGoalId();

                if (storedCurrent == null) {
                    current.point(null);
                } else if (tree.order().isActive(storedCurrent)) {
                    current.point(storedCurrent);
                } else {
                    // Pointer invalid → fallback
                    current.toFirstActiveLeaf(tree.order());
                }
            } else {
                // No SystemState at all → legacy fallback
                current.toFirstActiveLeaf(tree.order());
            }

            // Persist authoritative pointers back (normalizes state)
            commands.persistPointersToGraph();

            // Snapshot to JSON (derived)
            tree.stackFile().startOver();
            commands.persist();

            log.info("T4-MJ: GoalStack was missing -- the goal tree was read from the graph and written back to it");

        } catch (Exception e) {
            log.error("Failed to sync goal stack from Neo4j", e);
        }
    }

    public void logGoalTree() {
        GoalEntity root = tree.goals.get(tree.rootId);
        if (root == null) {
            log.warn("No root goal defined.");
            return;
        }
        logGoalRecursive(root, 0);
    }

    private void logGoalRecursive(GoalEntity goal, int depth) {
        String indent = "  ".repeat(depth);
        log.info("{}- [{}] {}", indent, goal.getStatus(), goal.getDescription());
        for (GoalEntity sub : tree.order().children(goal.getId())) {
            logGoalRecursive(sub, depth + 1);
        }
    }
}
