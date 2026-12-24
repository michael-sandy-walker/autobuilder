package com.walpro.autobuilder.run;

import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.merge.RolledBackReport;

import java.util.List;
import java.util.Map;

/**
 * What a strategy sees of a cycle when it chooses the next step: the goal in work, what the cycle and the ones before it
 * showed, and the strategy's own signals. It only reads. What a strategy wants changed it returns as {@link Signals}.
 */
public interface StrategyView {

    String cycleName();

    String parentCycleName();

    String lastAttemptId();

    String parentAttemptId();

    String outputPath();

    String currentGoalId();

    String currentGoalDescription();

    String currentSubGoalId();

    List<? extends GoalView> remainingGoals();

    ProjectDiffResult projectDiff();

    PlannerOutcome plannerOutcome();

    List<String> skippedGoals();

    EvolutionOutcome evolutionOutcome();

    EvolutionOutcome lastEvolutionOutcome();

    EvaluationOutcome evaluationOutcome();

    GoalProgressState goalProgress();

    Double lastScore();

    MutationAcceptanceState mutationState();

    boolean merged();

    boolean rolledBackThisCycle();

    boolean subgoalPromoted();

    boolean evolutionRanThisCycle();

    String lastEvolutionFingerprint();

    String lastEvaluatedEvolutionFingerprint();

    int evaluatorRepeatRetries();

    boolean evolutionFingerprintChangedThisCycle();

    boolean unmergedEvolutionWork();

    DeliberationResult deliberationResult();

    boolean stagnationCircuitBreakerActive();

    boolean steeringSuppressed();

    ScopeGuardResult scopeGuardResult();

    BuildOutcome buildOutcome();

    BuildOutcome lastProbeOutcome();

    RolledBackReport lastRollback();

    int sameFailureStreak();

    String sameFailureStreakKey();

    Map<Integer, Boolean> cumulativeCriteriaStatus();

    int lastCriteriaPassCount();

    int cumulativeStagnatingCycles();

    String goalExhaustedReason();

    String pausedReason();

    RequestChannel requests();

    ParticipationWindows windows();

    default Signals signals() {
        return new Signals(requests(), windows());
    }

    /** The cycle as it would look with {@code signals}; nothing is changed by it. */
    StrategyView with(Signals signals);

    default boolean hasWindow(String role) {
        return windows().hasActive(role);
    }

    default boolean hasWindowAtLeast(String role, double minBoost) {
        return windows().hasActive(role) && windows().boost(role) >= minBoost;
    }

    default double windowBoost(String role) {
        return windows().boost(role);
    }

    default boolean hasOpenRequest(SignalType kind) {
        return requests().hasOpen(kind);
    }

    default boolean hasStrongRequest(SignalType kind, double minUrgency) {
        return requests().hasOpen(kind) && requests().urgency(kind) >= minUrgency;
    }

    default double requestUrgency(SignalType kind) {
        return requests().urgency(kind);
    }
}
