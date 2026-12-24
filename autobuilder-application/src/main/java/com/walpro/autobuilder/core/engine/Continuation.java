package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

import java.util.Map;
import java.util.Optional;

/**
 * T4-MF: whether and how the run goes on, as its strategy judges it between cycles; {@link ExecutionStrategy} is the
 * strategy's other half, inside a cycle. Each strategy brings its own, chosen by the same
 * {@code autobuilder.engine.strategy}; {@link AdaptiveContinuation} is the default's.
 *
 * <p>It answers and counts, and changes nothing else: the cycle applies what it decides. The stops that hold whichever
 * strategy runs (a withdrawn verifier, the model endpoint away) are not asked here.
 */
public interface Continuation {

    /** After every cycle that ran. */
    Optional<Stop> afterCycle(StrategyView cycle);

    /**
     * What a stagnating cycle asks for.
     *
     * @param stop      the run should stop; the rest then does not count
     * @param breakerOn the stagnation breaker comes on: the planner only prunes, interpretation asks for no replan
     * @param signals   the strategy's signals from here on
     */
    record Recovery(Optional<Stop> stop, boolean breakerOn, Signals signals) {
    }

    Recovery afterStagnatingCycle(StrategyView cycle);

    /** The last look before {@code stop} found finished work or a repair to make: the run goes on. */
    void rescued(Stop stop);

    /** The current subgoal is fulfilled: stagnation starts again. */
    void subgoalFulfilled();

    /** A change was merged. */
    void merged();

    // ---- a subgoal is exhausted: asked in this order ---------------------------------------------------------

    /**
     * Whether a subgoal that merged in the cycle that exhausted it goes on.
     *
     * @param postponedSoFar how often its give-up was already postponed
     */
    boolean postponeGiveUp(String subGoalId, int postponedSoFar);

    /** Whether it may be re-scoped to what is unmet, or divided, instead of given up. */
    boolean mayRestructure();

    /** It was. */
    void restructured();

    /** Counts one more attempt at a required subgoal and says whether it gets it. */
    boolean retry(String subGoalId, int unmetCriteria);

    /** How many were given up in a row, and whether that is a runaway: then the run stops. */
    record GiveUp(int inARow, boolean runaway) {
    }

    GiveUp givenUp(String subGoalId);

    /** The strategy's signals after a give-up the run survives. */
    Signals afterGiveUp(StrategyView cycle);

    // ---- what is counted, checkpointed with the run's brakes ("runBrakes") -------------------------------------

    /** A strategy that does not count one of these leaves it at zero. */
    record Counters(int consecutiveZeroWorkCycles, int consecutivePlannerEmptyOutputCycles,
                    int consecutiveStagnatingCyclesWithoutMerge, int consecutiveSubgoalExhaustionsWithoutMerge,
                    Map<String, Integer> subgoalRetryCount) {
    }

    Counters counters();

    /** @param counters what a point recorded; null to start again at zero */
    void restore(Counters counters);
}
