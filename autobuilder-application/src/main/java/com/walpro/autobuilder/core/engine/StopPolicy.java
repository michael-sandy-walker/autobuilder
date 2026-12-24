package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.build.TreeCompiler;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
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
 * {@code RunCoordinator}'s "runBrakes" (see {@link #counters()} and {@link #restore}).
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the zero-work, planner-empty, stagnation and exhaustion streaks and the retry counts; captured and "
                + "restored with the run's brakes (\"runBrakes\")")
public class StopPolicy {

    /** The halt reason when only a requirement no kept test answers stands between the root and closure (T6-U). */
    public static final String UNANSWERABLE_HALT = "requirement-no-test-answers";

    /** The pause reasons while the project journal lets nobody verify a tree, or judge criteria (T4-ME). */
    public static final String VERIFIER_WITHDRAWN = "verifier-withdrawn";
    public static final String CRITERIA_JUDGE_WITHDRAWN = "criteria-judge-withdrawn";
    public static final String DERIVED_TESTS_WITHDRAWN = "derived-tests-withdrawn";

    /** T1-FL: the pause reason reserved for breaker-caused pauses; only these resume when its cooldown ends. */
    public static final String LLM_BREAKER_PAUSE_REASON = "llm-circuit-breaker";

    /** The pause reason of an exhausted root goal. */
    public static final String ROOT_EXHAUSTION = "root-exhaustion";

    private final RunSettings settings;
    private final GoalProgression goalProgression;
    private final StuckLayer stuckLayer;
    private final LlmCircuitBreaker llmCircuitBreaker;
    private final TreeCompiler compiler;
    private final CriteriaVerificationService criteria;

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

    /**
     * T1-AK: subgoals exhausted in a row without a merge -- given up, re-scoped to their residue or divided. At
     * {@link RunSettings#maxSubgoalExhaustions} the run escalates to root exhaustion.
     */
    private int consecutiveSubgoalExhaustionsWithoutMerge;

    /** T2-EI slice 1b: the retries each exhausted subgoal has used; a merge refreshes them all. */
    private final java.util.Map<String, Integer> subgoalRetryCount = new java.util.HashMap<>();

    /**
     * T1-BY: how many times in a row a merging subgoal's give-up may be postponed. Prevents an immortal subgoal that
     * keeps producing accepted-but-plateau merges.
     */
    static final int MAX_POSTPONED_GIVE_UPS = 3;

    /** The halt reason when a subgoal is exhausted but none is current (T1-AR fix 1). */
    public static final String NULL_SUBGOAL_HALT = "null-subgoal-halt";

    public StopPolicy(RunSettings settings, GoalProgression goalProgression, StuckLayer stuckLayer,
                      LlmCircuitBreaker llmCircuitBreaker, TreeCompiler compiler,
                      CriteriaVerificationService criteria) {
        this.settings = settings;
        this.goalProgression = goalProgression;
        this.stuckLayer = stuckLayer;
        this.llmCircuitBreaker = llmCircuitBreaker;
        this.compiler = compiler;
        this.criteria = criteria;
    }

    /** The tests written from the requirements' wording; absent when they are switched off. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useDerivedTests(com.walpro.autobuilder.goal.DerivedTests derivedTests) {
        this.derivedTests = derivedTests;
    }

    private com.walpro.autobuilder.goal.DerivedTests derivedTests;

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
     * T4-ME: someone withdrew the verifier, the criteria judge or, while a marked requirement still waits for its tests,
     * one that writes them in the project journal. Without the first no change can be merged, without the others no goal
     * closed, until it is allowed again; so the run pauses at once and says why,
     * instead of trying again every cycle. The goal is not exhausted: once allowed, the run goes on where it stood. Not when the cycle
     * already pauses or exhausts the goal for another reason.
     */
    public Optional<Halt> checkWithdrawn(CycleContextData context) {
        if (context.pausedReason() != null || context.goalExhaustedReason() != null) return Optional.empty();
        Optional<String> withheld = compiler.withheld();
        if (withheld.isPresent()) {
            log.error("T4-ME: nothing can be verified: {}. No change can be merged and no goal closed. Pausing for review.",
                    withheld.get());
            return Optional.of(new Halt(VERIFIER_WITHDRAWN, false, 1));
        }
        withheld = criteria.withheld();
        if (withheld.isPresent()) {
            log.error("T4-ME: no criterion can be judged: {}. No goal can be closed. Pausing for review.", withheld.get());
            return Optional.of(new Halt(CRITERIA_JUDGE_WITHDRAWN, false, 1));
        }
        if (derivedTests == null) return Optional.empty();
        withheld = derivedTests.withheld();
        if (withheld.isEmpty()) {
            derivedTests.goOn();
            return Optional.empty();
        }
        log.error("T4-ME: a requirement's tests cannot be written: {}. The goal cannot be closed without them. Pausing for"
                + " review.", withheld.get());
        return Optional.of(new Halt(DERIVED_TESTS_WITHDRAWN, false, 1));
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

    // ---- the exhaustion ladder (SUBGOAL_EXHAUSTED) ------------------------------------------------------------

    /**
     * T1-AR fix 2, T1-BY: a subgoal that merged in the cycle that exhausted it is not given up yet -- at most
     * {@link #MAX_POSTPONED_GIVE_UPS} times in a row.
     *
     * @param postponedSoFar how often this subgoal's give-up was already postponed
     */
    public boolean postponeGiveUp(String subGoalId, int postponedSoFar) {
        if (postponedSoFar < MAX_POSTPONED_GIVE_UPS) {
            log.info("SUBGOAL_EXHAUSTED but merge occurred — postponing the give-up (count={}/{}) for subGoalId={}.",
                    postponedSoFar + 1, MAX_POSTPONED_GIVE_UPS, subGoalId);
            return true;
        }
        log.warn("SUBGOAL_EXHAUSTED + merge occurred but postponement cap reached ({}/{}) — giving it up for subGoalId={}.",
                postponedSoFar, MAX_POSTPONED_GIVE_UPS, subGoalId);
        return false;
    }

    /**
     * T1-AR fix 1: exhausted with no current subgoal -- every subgoal is already given up, nothing can recover; the run
     * halts. Returns the reason.
     */
    public String noSubgoalToRecover() {
        log.error("SUBGOAL_EXHAUSTED with null currentSubGoalId — no subgoal to recover. Halting system.");
        return NULL_SUBGOAL_HALT;
    }

    /**
     * T4-BP-4, T2-EJ: whether an exhausted subgoal may still be restructured (re-scoped to its residue, or divided)
     * instead of given up: only while one more exhaustion stays under the runaway cap -- at the cap the give-up wins.
     */
    public boolean mayRestructure() {
        return consecutiveSubgoalExhaustionsWithoutMerge + 1 < settings.maxSubgoalExhaustions();
    }

    /** An exhausted subgoal was restructured instead of given up: it counts toward the runaway as a give-up does. */
    public void restructured() {
        consecutiveSubgoalExhaustionsWithoutMerge++;
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    /**
     * T2-EI slice 1b: a required subgoal's earned retry. The budget is one attempt per currently unmet criterion (the
     * caller counts them, floor 1 there); this counts the attempt and says whether it is within the budget.
     */
    public boolean retry(String subGoalId, int budget) {
        int used = subgoalRetryCount.merge(subGoalId, 1, Integer::sum);
        if (used <= budget) {
            consecutiveStagnatingCyclesWithoutMerge = 0;
            log.warn("T2-EI slice 1b: required subgoal {} exhausted — retry {}/{} (budget = unmet criteria; reset stagnation, not giving up)",
                    subGoalId, used, budget);
            return true;
        }
        log.warn("T2-EI slice 1b: required subgoal {} exhausted its retry budget ({}/{}, budget = unmet criteria) — giving up",
                subGoalId, used, budget);
        return false;
    }

    /** A subgoal is given up: how many were given up in a row, and whether that is the exhaustion runaway (T1-AK). */
    public record GiveUp(int inARow, boolean runaway) {
    }

    public GiveUp givenUp(String subGoalId) {
        consecutiveSubgoalExhaustionsWithoutMerge++;
        consecutiveStagnatingCyclesWithoutMerge = 0;
        log.warn("Subgoal exhausted (subGoalId={}, consecutiveWithoutMerge={}/{}). Marking GIVEN_UP and recovering.",
                subGoalId, consecutiveSubgoalExhaustionsWithoutMerge, settings.maxSubgoalExhaustions());
        boolean runaway = consecutiveSubgoalExhaustionsWithoutMerge >= settings.maxSubgoalExhaustions();
        if (runaway) {
            log.error("Exhaustion runaway detected: {} consecutive subgoal exhaustions without a merge. Escalating to root exhaustion — manual input required.",
                    consecutiveSubgoalExhaustionsWithoutMerge);
        }
        return new GiveUp(consecutiveSubgoalExhaustionsWithoutMerge, runaway);
    }

    // ---- the LLM breaker, the root, and which halts a rewind may answer -----------------------------------------

    /**
     * T1-FL: a breaker-caused pause is a suspension, not a terminal. The breaker's timed open (T1-FD) already encodes
     * when the next attempt is allowed; once its cooldown elapses the pause episode is over -- otherwise the
     * self-recovering breaker is frozen into a permanent halt and a transient model outage kills the whole run. Only
     * the breaker's own pause reason resumes (permanent opens keep the breaker open; a person's pause and the
     * exhaustion halts are untouched).
     */
    public boolean breakerCooldownOver(CycleContextData context) {
        if (context == null || !LLM_BREAKER_PAUSE_REASON.equals(context.pausedReason()) || llmCircuitBreaker.isOpen()) {
            return false;
        }
        log.info("LLM circuit breaker cooldown elapsed — resuming from the breaker pause (cycle {}).", context.cycleName());
        return true;
    }

    /** T1-FD: while the LLM circuit breaker is open no cycle runs; the run pauses with the breaker's reason. */
    public Optional<String> breakerOpen() {
        if (!llmCircuitBreaker.isOpen()) return Optional.empty();
        log.error("LLM circuit breaker is open ({}). Pausing autobuilder.", llmCircuitBreaker.pauseReason());
        return Optional.of(LLM_BREAKER_PAUSE_REASON);
    }

    /** The root goal is exhausted: the run pauses for a person. Returns the reason. */
    public String rootExhausted(String rootGoalId) {
        log.warn("Root goal exhausted (goalId={}). Pausing — manual input required.", rootGoalId);
        return ROOT_EXHAUSTION;
    }

    /**
     * T1-GP: the halts a rewind may answer -- the loop's own judgement that the path it is on is bad. Every other
     * pause is left alone: a person asked the loop to stop ({@code user-pause}, {@code user-edit}), the loop asked a
     * person ({@code diagnosis-request-unresolved}, T4-EU; {@code requirement-no-test-answers}, T6-U, where a different
     * path meets the same frozen tests; {@code verifier-withdrawn},
     * {@code criteria-judge-withdrawn} and {@code derived-tests-withdrawn}, T4-ME), or it waits for the model endpoint ({@code llm-circuit-breaker}).
     *
     * <p>An allow-list, not a deny-list, because the deny-list failed the dangerous way: T4-EU's reason was minted in
     * another class and never added, so its escalations were rewound three times of four ({@code data/gradient},
     * 2026-11-13), and {@code user-edit} was never on it either. A reason missing from this list costs a rewind
     * the operator can still ask for; a reason missing from the old one overrode the operator.
     */
    static final java.util.Set<String> REWINDABLE_HALTS = java.util.Set.of(
            com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.HALT_SOURCE, "exhaustion-runaway", "stagnation-runaway", ROOT_EXHAUSTION,
            "build-blocked-deadlock", "empty-backlog-injection-limit", NULL_SUBGOAL_HALT, "planner-output-truncated");

    /** T1-GP: whether a halt with this reason may be answered by going back to an earlier point instead. */
    public boolean rewindsInsteadOfHalting(String pausedReason) {
        return pausedReason != null && REWINDABLE_HALTS.contains(pausedReason);
    }

    /** A merge is progress: every streak this policy counts starts again, and every retry budget is refreshed. */
    public void merged() {
        consecutiveZeroWorkCycles = 0;
        consecutivePlannerEmptyOutputCycles = 0;
        consecutiveStagnatingCyclesWithoutMerge = 0;
        consecutiveSubgoalExhaustionsWithoutMerge = 0;
        subgoalRetryCount.clear();
    }

    // ---- the streaks, checkpointed with the run's brakes -----------------------------------------------------------

    /** The streaks as the "runBrakes" snapshot records them. */
    public record Counters(int consecutiveZeroWorkCycles, int consecutivePlannerEmptyOutputCycles,
                           int consecutiveStagnatingCyclesWithoutMerge, int consecutiveSubgoalExhaustionsWithoutMerge,
                           java.util.Map<String, Integer> subgoalRetryCount) {
    }

    public Counters counters() {
        return new Counters(consecutiveZeroWorkCycles, consecutivePlannerEmptyOutputCycles,
                consecutiveStagnatingCyclesWithoutMerge, consecutiveSubgoalExhaustionsWithoutMerge,
                new java.util.TreeMap<>(subgoalRetryCount));
    }

    /** Puts back the streaks a point recorded; zero when it recorded none. */
    public void restore(Counters counters) {
        consecutiveZeroWorkCycles = counters == null ? 0 : counters.consecutiveZeroWorkCycles();
        consecutivePlannerEmptyOutputCycles = counters == null ? 0 : counters.consecutivePlannerEmptyOutputCycles();
        consecutiveStagnatingCyclesWithoutMerge = counters == null ? 0 : counters.consecutiveStagnatingCyclesWithoutMerge();
        consecutiveSubgoalExhaustionsWithoutMerge = counters == null ? 0 : counters.consecutiveSubgoalExhaustionsWithoutMerge();
        subgoalRetryCount.clear();
        if (counters != null && counters.subgoalRetryCount() != null) subgoalRetryCount.putAll(counters.subgoalRetryCount());
    }
}
