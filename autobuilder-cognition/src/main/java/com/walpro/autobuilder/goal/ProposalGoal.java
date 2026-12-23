package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalView;

import java.util.List;

/**
 * The subgoal a proposal was made for, found by the id the proposal carries. The evaluation, the scope review, the merge
 * and the progress of a proposal each read the cycle about that subgoal, whichever one the planner has made current since:
 * seven proposals were judged against a subgoal added after them, and refused by the journal, which holds each under its
 * own (firestarter, 2026-12-14 to 2026-12-23).
 */
public final class ProposalGoal {

    private ProposalGoal() {}

    /** The cycle about its proposal's subgoal; as it is when it has no proposal, or is about that subgoal already. */
    public static CycleContextData of(CycleContextData cycle, GoalTree tree) {
        if (cycle == null || cycle.proposalSubGoalId() == null
                || cycle.proposalSubGoalId().equals(cycle.currentSubGoalId())) return cycle;
        GoalView goal = tree.getGoalById(cycle.proposalSubGoalId());
        return goal == null ? cycle : about(cycle, goal, tree);
    }

    /** Whether the cycle's proposal was made for {@code goalId} and has not been evaluated yet. */
    public static boolean awaitsEvaluation(CycleContextData cycle, String goalId) {
        String madeFor = cycle.proposalSubGoalId() != null ? cycle.proposalSubGoalId() : cycle.currentSubGoalId();
        return goalId.equals(madeFor) && cycle.lastEvolutionFingerprint() != null
                && !cycle.lastEvolutionFingerprint().equals(cycle.lastEvaluatedEvolutionFingerprint());
    }

    /** The cycle about {@code goal}: everything it says of the subgoal's definition, read from the tree. */
    public static CycleContextData about(CycleContextData cycle, GoalView goal, GoalTree tree) {
        List<String> criteria = goal.getMetadata() == null || goal.getAcceptanceCriteria() == null
                ? List.of() : goal.getAcceptanceCriteria();
        GoalView parent = goal.getParentId() == null ? null : tree.getGoalById(goal.getParentId());
        return cycle.withCurrentSubGoalId(goal.getId())
                .withCurrentSubGoalDescription(goal.getDescription())
                .withCurrentSubGoalCriteria(criteria.isEmpty() ? null : criteria)
                // T1-GU: the stamp travels with the criteria it indexes. Refreshed alone, the criteria of a
                // newly current subgoal were read with the previous subgoal's AUTHORED indices (2026-11-17: a
                // build-fix subgoal stamped 5 of 5 AUTHORED reached the evaluator with only [1] advisory).
                .withCurrentSubGoalAuthoredCriteria(criteria.isEmpty() ? null
                        : CriteriaBinding.authoredIndices(goal, criteria.size()))
                .withCurrentSubGoalParentId(goal.getParentId())
                .withPlanRationale(parent == null ? null : parent.getPlanning().rationale());
    }
}
