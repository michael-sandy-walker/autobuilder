package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.build.TreeCompiler;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.core.engine.Stop;
import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalProgression;
import com.walpro.autobuilder.run.CycleContextData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * The stops that hold whichever strategy runs: what the run needs is withdrawn or away, or only a person can answer.
 * What a strategy makes of its own progress is {@link com.walpro.autobuilder.core.engine.Continuation}'s. It changes no
 * goal, signal or context: the caller applies what it decides.
 */
@Slf4j
@Component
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

    private final GoalProgression goalProgression;
    private final StuckLayer stuckLayer;
    private final LlmCircuitBreaker llmCircuitBreaker;
    private final TreeCompiler compiler;
    private final CriteriaVerificationService criteria;

    /** The halt reason when a subgoal is exhausted but none is current (T1-AR fix 1). */
    public static final String NULL_SUBGOAL_HALT = "null-subgoal-halt";

    public StopPolicy(GoalProgression goalProgression, StuckLayer stuckLayer, LlmCircuitBreaker llmCircuitBreaker,
                      TreeCompiler compiler, CriteriaVerificationService criteria) {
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
     * T4-ME: someone withdrew the verifier, the criteria judge or, while a marked requirement still waits for its tests,
     * one that writes them in the project journal. Without the first no change can be merged, without the others no goal
     * closed, until it is allowed again; so the run pauses at once and says why,
     * instead of trying again every cycle. The goal is not exhausted: once allowed, the run goes on where it stood. Not when the cycle
     * already pauses or exhausts the goal for another reason.
     */
    public Optional<Stop> checkWithdrawn(CycleContextData context) {
        if (context.pausedReason() != null || context.goalExhaustedReason() != null) return Optional.empty();
        Optional<String> withheld = compiler.withheld();
        if (withheld.isPresent()) {
            return Optional.of(Stop.now(VERIFIER_WITHDRAWN, false, 1, "T4-ME: nothing can be verified: " + withheld.get()
                    + ". No change can be merged and no goal closed. Pausing for review."));
        }
        withheld = criteria.withheld();
        if (withheld.isPresent()) {
            return Optional.of(Stop.now(CRITERIA_JUDGE_WITHDRAWN, false, 1, "T4-ME: no criterion can be judged: "
                    + withheld.get() + ". No goal can be closed. Pausing for review."));
        }
        if (derivedTests == null) return Optional.empty();
        withheld = derivedTests.withheld();
        if (withheld.isEmpty()) {
            derivedTests.goOn();
            return Optional.empty();
        }
        return Optional.of(Stop.now(DERIVED_TESTS_WITHDRAWN, false, 1, "T4-ME: a requirement's tests cannot be written: "
                + withheld.get() + ". The goal cannot be closed without them. Pausing for review."));
    }

    /**
     * T6-U: the root would have closed but for a requirement no kept test answers. The tests are frozen, so nothing the
     * run does can lift the refusal; halt honestly now rather than refuse it every cycle to the deadline (field112: 31
     * to 77 refusals per receiver-questions run). Not when the cycle already exhausted the goal for another reason.
     */
    public Optional<Stop> unanswerableAtClosure(CycleContextData context) {
        Optional<String> unanswerable = goalProgression.unanswerableAtClosure();
        if (unanswerable.isEmpty() || context.goalExhaustedReason() != null) return Optional.empty();
        return Optional.of(Stop.now(UNANSWERABLE_HALT, true, 1, "T6-U: the root cannot close in this run -- "
                + unanswerable.get() + ". Pausing for review."));
    }

    /**
     * T4-EU: a closure refusal came back after everything that could be asked of it was asked. The next cycle would
     * hear the same words; the run pauses with the diagnosis request as the reason. Not when the cycle already pauses
     * or exhausts the goal for another reason -- the request is then taken and dropped, as before.
     */
    public Optional<Stop> unresolvedDiagnosis(CycleContextData context) {
        Optional<String> unresolved = stuckLayer.takePauseRequest();
        if (unresolved.isEmpty() || context.pausedReason() != null || context.goalExhaustedReason() != null) {
            return Optional.empty();
        }
        return Optional.of(Stop.now(unresolved.get(), false, 1, "T4-EU: a diagnosis ended without a fix and the refusal"
                + " returned. Pausing for review -- the request and what was read are in the log above and in "
                + StuckLayer.LEDGER_PATH + "."));
    }

    /**
     * T1-AR fix 1: exhausted with no current subgoal -- every subgoal is already given up, nothing can recover; the run
     * halts. Returns the reason.
     */
    public String noSubgoalToRecover() {
        log.error("SUBGOAL_EXHAUSTED with null currentSubGoalId — no subgoal to recover. Halting system.");
        return NULL_SUBGOAL_HALT;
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
}
