package com.walpro.autobuilder.goal;

import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * T4-CD slice 1: loaded state is hypothesis, not fact. A resumed run re-grounds every ACTIVE subgoal: the journal
 * records the subgoal as REGROUNDED, and the prior run's per-subgoal state is dropped:
 * <ul>
 *   <li>{@code criteriaPassStatus} -- banked criteria reads re-derive against the restored artifact via the loop's
 *       own verification. Terminal goals keep their banks: the completion edge (T4-BP-3) re-verifies every ledger
 *       criterion before any closure.</li>
 *   <li>{@code subgoalRequests} and {@code criteriaFailStreak} -- run-scoped brake state that T2-BK/T4-BZ-3 persist
 *       on the entity for restarts INSIDE a run. Across a run boundary they are the parent's brakes (reset decision
 *       table: default RESET). The first field resume (2026-07-17 run 3) starved evolution for 21 cycles because the
 *       parent's restored REPETITION_DETECTED/DIVERGENCE_REQUEST requests suppressed the cycle-start window seeding
 *       ({@code ExecutionStrategy.startCycle} correctly abstains while any carrier is non-empty).</li>
 * </ul>
 * Called once, by the resume of a kernel lineage in {@code ProjectLifecycle}.
 */
public final class ResumeRegrounding {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same line. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ResumeRegrounding.class);

    /**
     * The per-subgoal state a run keeps on the entity and the next run must not inherit. T4-MJ: run-scoped working
     * state by design -- not part of a goal's definition and not journaled (the journal's criterion assessments,
     * recorded at closure against the published versions, are the evidence a closure rests on); its owner is the
     * planner's own record of the goal (GoalStack), and this list is where a new run lets it go.
     */
    private static final List<String> RUN_SCOPED_KEYS =
            List.of(CriteriaLedger.RESULTS, GoalWorkingState.SUBGOAL_REQUESTS, CriteriaLedger.FAIL_STREAKS);

    private final GoalTree tree;
    private final GoalCommands commands;

    public ResumeRegrounding(GoalTree tree, GoalCommands commands) {
        this.tree = tree;
        this.commands = commands;
    }

    /** @return the number of ACTIVE subgoals that had run-scoped state to drop */
    public int reground(String reason) {
        int touched = 0;
        for (GoalEntity goal : tree.allGoalEntities()) {
            if (goal.getType() != GoalType.SUBGOAL || goal.getStatus() != GoalStatus.ACTIVE) continue;
            commands.recordGoalDisposition(goal, GoalDisposition.REGROUNDED, List.of(), reason);
            if (dropRunScopedState(goal)) {
                commands.saveGoalMetadata(goal);
                touched++;
            }
        }
        if (touched > 0) {
            log.info("T4-CD: re-grounded {} ACTIVE subgoal(s) (banks + run-scoped entity state dropped) — {}",
                    touched, reason);
            commands.persist();
        }
        return touched;
    }

    /** Removes the run-scoped keys; true when one of them held something (an empty bank counts as nothing). */
    private static boolean dropRunScopedState(GoalEntity goal) {
        Map<String, Object> metadata = goal.getMetadata();
        if (metadata == null) return false;
        boolean dropped = false;
        for (String key : RUN_SCOPED_KEYS) {
            Object removed = metadata.remove(key);
            if (removed != null && !(removed instanceof Map<?, ?> map && map.isEmpty())) dropped = true;
        }
        return dropped;
    }
}
