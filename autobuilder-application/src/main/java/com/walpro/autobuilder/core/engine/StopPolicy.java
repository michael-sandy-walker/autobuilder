package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.service.RunSettings;
import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalProgression;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * T4-MC step 5a: whether the run goes on after a cycle -- the stop decisions, each judged from the state that triggers
 * it, apart from what the cycle does about it. A part of the adaptive strategy (T4-MF: "the strategy owns its
 * decisions about continuing"); it changes no goal, signal or context: the caller applies what it decides.
 *
 * <p>Holds the streaks the decisions count. They are checkpointed with the run's other brakes, under
 * {@code AutobuilderService}'s "runBrakes" (see {@link #counters()} and {@link #restore}), until T4-MC step 5b/5c
 * gives the run's state its own holders.
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the zero-work, planner-empty and stagnation streaks; captured and restored with the run's brakes "
                + "(\"runBrakes\")")
public class StopPolicy {

    /** The halt reason when only a requirement no kept test answers stands between the root and closure (T6-U). */
    public static final String UNANSWERABLE_HALT = "requirement-no-test-answers";

    private final RunSettings settings;
    private final GoalProgression goalProgression;
    private final StuckLayer stuckLayer;

    /** T1-EB: consecutive cycles without any work while the build is broken. */
    private int consecutiveZeroWorkCycles;

    /** T1-EI: consecutive cycles whose planner proposals were all blocked as duplicates, without a merge. */
    private int consecutivePlannerEmptyOutputCycles;

    /**
     * T1-AH: consecutive STAGNATING cycles without a merge. The circuit breaker activates at
     * {@link #STAGNATION_BREAKER_THRESHOLD}; the run halts at {@link #STAGNATION_PAUSE_THRESHOLD}.
     */
    private int consecutiveStagnatingCyclesWithoutMerge;
    static final int STAGNATION_BREAKER_THRESHOLD = 5;
    static final int STAGNATION_PAUSE_THRESHOLD = 10;

    public StopPolicy(RunSettings settings, GoalProgression goalProgression, StuckLayer stuckLayer) {
        this.settings = settings;
        this.goalProgression = goalProgression;
        this.stuckLayer = stuckLayer;
    }

    /**
     * A decision to stop the run: the reason it pauses with, whether the goal counts as exhausted, and the streak that
     * led there (for the pause event).
     */
    public record Halt(String reason, boolean exhausts, int streak) {
    }

    /** What the planner-output check asks: nothing, or a last look for finished work before it halts. */
    public enum PlannerStall { NONE, VERIFY_BEFORE_HALT }

    /**
     * What a stagnating cycle asks: nothing counted (no subgoal is current), recover, recover with the circuit breaker
     * on, or a last look for finished work before the run halts.
     */
    public enum Stagnation { NO_SUBGOAL, RECOVER, BREAKER, VERIFY_BEFORE_HALT }

    /**
     * T1-EB: the build-blocked deadlock. When the build is broken and nothing happened at all -- no merge, no mutation
     * proposed, no rollback, no agent produced an outcome -- the streak grows; any work, or a build that is not broken,
     * ends it. At the limit the run halts for a person.
     */
    public Optional<Halt> afterBuildBlockedCycle(CycleContextData context) {
        if (!DerivedFacts.buildBroken(context)) {
            consecutiveZeroWorkCycles = 0;
            return Optional.empty();
        }
        boolean anyAgentRan = context.evolutionOutcome() != null
                || context.evaluationOutcome() != null
                || context.plannerOutcome() != null;
        boolean zeroWork = !context.merged()
                && context.mutationState() == null
                && !context.rolledBackThisCycle()
                && !anyAgentRan;
        if (!zeroWork) {
            consecutiveZeroWorkCycles = 0;
            return Optional.empty();
        }
        consecutiveZeroWorkCycles++;
        log.warn("T1-EB: zero-work cycle with BUILD_BROKEN active (consecutiveZeroWorkCycles={}/{})",
                consecutiveZeroWorkCycles, settings.zeroWorkLimit());
        if (consecutiveZeroWorkCycles < settings.zeroWorkLimit()) return Optional.empty();
        log.error("T1-EB: build-blocked deadlock — {} consecutive zero-work cycles. Pausing — manual intervention required.",
                consecutiveZeroWorkCycles);
        return Optional.of(new Halt("build-blocked-deadlock", true, consecutiveZeroWorkCycles));
    }

    /**
     * T1-EI: the planner-output-truncated backstop. A cycle whose planner proposals were all blocked as duplicates
     * (skipped, none injected) without a merge grows the streak; a merge, or a planner answer with nothing skipped, ends
     * it. At the limit the caller first looks for finished work (T2-EH: verify before pausing) and reports what it found
     * through {@link #plannerStallBroken} or {@link #plannerStallHalt}.
     */
    public PlannerStall afterPlannerOutput(CycleContextData context) {
        boolean plannerEmptyOutput = context.plannerOutcome() != null
                && context.plannerOutcome().updated()
                && context.skippedGoals() != null
                && !context.skippedGoals().isEmpty()
                && !context.merged();
        if (!plannerEmptyOutput) {
            if (context.merged() || (context.plannerOutcome() != null && context.skippedGoals() == null)) {
                consecutivePlannerEmptyOutputCycles = 0;
            }
            return PlannerStall.NONE;
        }
        consecutivePlannerEmptyOutputCycles++;
        log.warn("T1-EI: planner-empty-output cycle (consecutive={}/{})",
                consecutivePlannerEmptyOutputCycles, settings.plannerEmptyOutputLimit());
        return consecutivePlannerEmptyOutputCycles >= settings.plannerEmptyOutputLimit()
                ? PlannerStall.VERIFY_BEFORE_HALT : PlannerStall.NONE;
    }

    /** T2-EH: the last look found finished work, so the planner stall is over. */
    public void plannerStallBroken() {
        consecutivePlannerEmptyOutputCycles = 0;
    }

    /** T1-EI: the last look found nothing to promote; the run halts for review. */
    public Halt plannerStallHalt() {
        log.error("T1-EI: planner-output truncation — {} consecutive empty-output cycles; verify-before-pause found nothing to promote. Pausing for review.",
                consecutivePlannerEmptyOutputCycles);
        return new Halt("planner-output-truncated", true, consecutivePlannerEmptyOutputCycles);
    }

    /**
     * T6-U: the root would have closed but for a requirement no kept test answers. The tests are frozen, so nothing the
     * run does can lift the refusal; halt honestly now rather than refuse it every cycle to the deadline (field112: 31
     * to 77 refusals per receiver-questions run). Not when the cycle already exhausted the goal for another reason.
     */
    public Optional<Halt> unanswerableAtClosure(CycleContextData context) {
        Optional<String> unanswerable = goalProgression.unanswerableAtClosure();
        if (unanswerable.isEmpty() || context.goalExhaustedReason() != null) return Optional.empty();
        log.error("T6-U: the root cannot close in this run -- {}. Pausing for review.", unanswerable.get());
        return Optional.of(new Halt(UNANSWERABLE_HALT, true, 1));
    }

    /**
     * T4-EU: a closure refusal came back after everything that could be asked of it was asked. The next cycle would
     * hear the same words; the run pauses with the diagnosis request as the reason. Not when the cycle already pauses
     * or exhausts the goal for another reason -- the request is then taken and dropped, as before.
     */
    public Optional<Halt> unresolvedDiagnosis(CycleContextData context) {
        Optional<String> unresolved = stuckLayer.takePauseRequest();
        if (unresolved.isEmpty() || context.pausedReason() != null || context.goalExhaustedReason() != null) {
            return Optional.empty();
        }
        log.error("T4-EU: a diagnosis ended without a fix and the refusal returned. Pausing for review -- the"
                + " request and what was read are in the log above and in {}.", StuckLayer.LEDGER_PATH);
        return Optional.of(new Halt(unresolved.get(), false, 1));
    }

    /**
     * T1-AH: a cycle ended STAGNATING. With no current subgoal nothing is counted (T1-BU: no agent can merge then, so
     * it is a structural wait, and counting it would hold the breaker on and block the T1-AD re-plan). Otherwise the
     * streak grows: at {@link #STAGNATION_BREAKER_THRESHOLD} the breaker comes on, at
     * {@link #STAGNATION_PAUSE_THRESHOLD} the caller first looks for finished work (T2-EO) and whether the artifact
     * packages (T2-EQ), and reports through {@link #stagnationRescued} or {@link #stagnationHalt}.
     */
    public Stagnation afterStagnatingCycle(CycleContextData context) {
        if (context.currentSubGoalId() == null) {
            log.debug("Cycle result STAGNATING with no active subgoal — skipping circuit-breaker count.");
            return Stagnation.NO_SUBGOAL;
        }
        consecutiveStagnatingCyclesWithoutMerge++;
        log.warn("Cycle result STAGNATING (consecutiveWithoutMerge={}/{}).",
                consecutiveStagnatingCyclesWithoutMerge, STAGNATION_PAUSE_THRESHOLD);
        if (consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_PAUSE_THRESHOLD) return Stagnation.VERIFY_BEFORE_HALT;
        if (consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_BREAKER_THRESHOLD) {
            log.warn("Stagnation circuit breaker activated (consecutiveWithoutMerge={}). Suppressing REPLAN_REQUESTED from interpretation; planner in prune-only mode.",
                    consecutiveStagnatingCyclesWithoutMerge);
            return Stagnation.BREAKER;
        }
        return Stagnation.RECOVER;
    }

    /** T2-EO, T2-EQ: the last look found finished work, or a packaging repair was raised: the stagnation is over. */
    public void stagnationRescued() {
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    /** The stagnation runaway: nothing finished, nothing to repair; the run halts for a person. Returns the reason. */
    public String stagnationHalt() {
        log.error("Stagnation runaway: {} consecutive stagnating cycles without a merge; verify-before-pause found nothing to promote. Pausing — manual input required.",
                consecutiveStagnatingCyclesWithoutMerge);
        return "stagnation-runaway";
    }

    /** The current subgoal changed course (fulfilled, re-scoped, retried, divided or given up): stagnation starts again. */
    public void stagnationReset() {
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    /** A merge is progress: every streak this policy counts starts again. */
    public void merged() {
        consecutiveZeroWorkCycles = 0;
        consecutivePlannerEmptyOutputCycles = 0;
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    // ---- the streaks, checkpointed with the run's brakes -----------------------------------------------------------

    /** The streaks as the "runBrakes" snapshot records them. */
    public record Counters(int consecutiveZeroWorkCycles, int consecutivePlannerEmptyOutputCycles,
                           int consecutiveStagnatingCyclesWithoutMerge) {
    }

    public Counters counters() {
        return new Counters(consecutiveZeroWorkCycles, consecutivePlannerEmptyOutputCycles,
                consecutiveStagnatingCyclesWithoutMerge);
    }

    /** Puts back the streaks a point recorded; zero when it recorded none. */
    public void restore(Counters counters) {
        consecutiveZeroWorkCycles = counters == null ? 0 : counters.consecutiveZeroWorkCycles();
        consecutivePlannerEmptyOutputCycles = counters == null ? 0 : counters.consecutivePlannerEmptyOutputCycles();
        consecutiveStagnatingCyclesWithoutMerge = counters == null ? 0 : counters.consecutiveStagnatingCyclesWithoutMerge();
    }
}
