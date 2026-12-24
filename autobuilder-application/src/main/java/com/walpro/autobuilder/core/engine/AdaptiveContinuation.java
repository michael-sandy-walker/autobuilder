package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.service.RunSettings;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * How the adaptive strategy goes on: it counts what happens in a row without a merge, asks for another plan and for
 * something different while it can, and stops the run when a streak reaches its limit.
 */
@Slf4j
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the zero-work, planner-empty, stagnation and exhaustion streaks and the retry counts; captured and "
                + "restored with the run's brakes (\"runBrakes\")")
public class AdaptiveContinuation implements Continuation {

    static final String BUILD_BLOCKED = "build-blocked-deadlock";
    static final String PLANNER_TRUNCATED = "planner-output-truncated";
    static final String STAGNATION_RUNAWAY = "stagnation-runaway";

    private final RunSettings settings;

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
    private final Map<String, Integer> subgoalRetryCount = new HashMap<>();

    /**
     * T1-BY: how many times in a row a merging subgoal's give-up may be postponed. Prevents an immortal subgoal that
     * keeps producing accepted-but-plateau merges.
     */
    static final int MAX_POSTPONED_GIVE_UPS = 3;

    public AdaptiveContinuation(RunSettings settings) {
        this.settings = settings;
    }

    /** Both are counted every cycle; they never stop the run together, one needs a planner answer, the other none. */
    @Override
    public Optional<Stop> afterCycle(StrategyView cycle) {
        Optional<Stop> deadlock = buildBlocked(cycle);
        Optional<Stop> truncated = plannerOutput(cycle);
        return deadlock.or(() -> truncated);
    }

    /**
     * T1-EB: the build-blocked deadlock. When the build is broken and nothing happened at all -- no merge, no mutation
     * proposed, no rollback, no agent produced an outcome -- the streak grows; any work, or a build that is not broken,
     * ends it. At the limit the run halts for a person.
     */
    private Optional<Stop> buildBlocked(StrategyView cycle) {
        boolean anyAgentRan = cycle.evolutionOutcome() != null
                || cycle.evaluationOutcome() != null
                || cycle.plannerOutcome() != null;
        boolean zeroWork = DerivedFacts.buildBroken(cycle)
                && !cycle.merged()
                && cycle.mutationState() == null
                && !cycle.rolledBackThisCycle()
                && !anyAgentRan;
        if (!zeroWork) {
            consecutiveZeroWorkCycles = 0;
            return Optional.empty();
        }
        consecutiveZeroWorkCycles++;
        log.warn("T1-EB: zero-work cycle with BUILD_BROKEN active (consecutiveZeroWorkCycles={}/{})",
                consecutiveZeroWorkCycles, settings.zeroWorkLimit());
        if (consecutiveZeroWorkCycles < settings.zeroWorkLimit()) return Optional.empty();
        return Optional.of(Stop.now(BUILD_BLOCKED, true, consecutiveZeroWorkCycles, "T1-EB: build-blocked deadlock — "
                + consecutiveZeroWorkCycles + " consecutive zero-work cycles. Pausing — manual intervention required."));
    }

    /**
     * T1-EI: the planner-output-truncated backstop. A cycle whose planner proposals were all blocked as duplicates
     * (skipped, none injected) without a merge grows the streak; a merge, or a planner answer with nothing skipped, ends
     * it. At the limit the run stops unless a last look finds finished work (T2-EH).
     */
    private Optional<Stop> plannerOutput(StrategyView cycle) {
        boolean plannerEmptyOutput = cycle.plannerOutcome() != null
                && cycle.plannerOutcome().updated()
                && cycle.skippedGoals() != null
                && !cycle.skippedGoals().isEmpty()
                && !cycle.merged();
        if (!plannerEmptyOutput) {
            if (cycle.merged() || (cycle.plannerOutcome() != null && cycle.skippedGoals() == null)) {
                consecutivePlannerEmptyOutputCycles = 0;
            }
            return Optional.empty();
        }
        consecutivePlannerEmptyOutputCycles++;
        log.warn("T1-EI: planner-empty-output cycle (consecutive={}/{})",
                consecutivePlannerEmptyOutputCycles, settings.plannerEmptyOutputLimit());
        if (consecutivePlannerEmptyOutputCycles < settings.plannerEmptyOutputLimit()) return Optional.empty();
        return Optional.of(Stop.unlessWorkIsFinished(PLANNER_TRUNCATED, true, consecutivePlannerEmptyOutputCycles,
                "T1-EI: planner-output truncation — " + consecutivePlannerEmptyOutputCycles + " consecutive empty-output"
                        + " cycles; verify-before-pause found nothing to promote. Pausing for review."));
    }

    /**
     * T1-AH: with no current subgoal nothing is counted or asked (T1-BU: no agent can merge then, so it is a structural
     * wait, and counting it would hold the breaker on and block the T1-AD re-plan). Otherwise the streak grows, and
     * until it stops the run each stagnating cycle asks for another plan and for something different.
     */
    @Override
    public Recovery afterStagnatingCycle(StrategyView cycle) {
        if (cycle.currentSubGoalId() == null) {
            log.debug("Cycle result STAGNATING with no active subgoal — skipping circuit-breaker count.");
            return new Recovery(Optional.empty(), false, cycle.signals());
        }
        consecutiveStagnatingCyclesWithoutMerge++;
        log.warn("Cycle result STAGNATING (consecutiveWithoutMerge={}/{}).",
                consecutiveStagnatingCyclesWithoutMerge, STAGNATION_PAUSE_THRESHOLD);
        if (consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_PAUSE_THRESHOLD) {
            return new Recovery(Optional.of(Stop.unlessWorkIsFinished(STAGNATION_RUNAWAY, false,
                    consecutiveStagnatingCyclesWithoutMerge, "Stagnation runaway: " + consecutiveStagnatingCyclesWithoutMerge
                            + " consecutive stagnating cycles without a merge; verify-before-pause found nothing to promote."
                            + " Pausing — manual input required.")), true, cycle.signals());
        }
        boolean breakerOn = consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_BREAKER_THRESHOLD;
        if (breakerOn) {
            log.warn("Stagnation circuit breaker activated (consecutiveWithoutMerge={}). Suppressing REPLAN_REQUESTED from interpretation; planner in prune-only mode.",
                    consecutiveStagnatingCyclesWithoutMerge);
        }
        return new Recovery(Optional.empty(), breakerOn, replan(cycle, "stagnation-recovery")
                .issue(ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "stagnation-recovery",
                        ChannelRequest.horizonFromDecay(1.0, 0.10))));
    }

    /** Another plan is asked for, unless one is asked for already. */
    private static Signals replan(StrategyView cycle, String source) {
        if (cycle.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 0.50)) return cycle.signals();
        return cycle.signals().issue(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, source,
                ChannelRequest.horizonFromDecay(1.0, 0.20)));
    }

    @Override
    public void rescued(Stop stop) {
        if (PLANNER_TRUNCATED.equals(stop.reason())) consecutivePlannerEmptyOutputCycles = 0;
        if (STAGNATION_RUNAWAY.equals(stop.reason())) consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    @Override
    public void subgoalFulfilled() {
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    /** T1-AR fix 2, T1-BY: at most {@link #MAX_POSTPONED_GIVE_UPS} times in a row. */
    @Override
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

    /** T4-BP-4, T2-EJ: only while one more exhaustion stays under the runaway cap -- at the cap the give-up wins. */
    @Override
    public boolean mayRestructure() {
        return consecutiveSubgoalExhaustionsWithoutMerge + 1 < settings.maxSubgoalExhaustions();
    }

    /** It counts toward the runaway as a give-up does. */
    @Override
    public void restructured() {
        consecutiveSubgoalExhaustionsWithoutMerge++;
        consecutiveStagnatingCyclesWithoutMerge = 0;
    }

    /** T2-EI slice 1b: the budget is one attempt per currently unmet criterion (the caller counts them, floor 1 there). */
    @Override
    public boolean retry(String subGoalId, int unmetCriteria) {
        int used = subgoalRetryCount.merge(subGoalId, 1, Integer::sum);
        if (used <= unmetCriteria) {
            consecutiveStagnatingCyclesWithoutMerge = 0;
            log.warn("T2-EI slice 1b: required subgoal {} exhausted — retry {}/{} (budget = unmet criteria; reset stagnation, not giving up)",
                    subGoalId, used, unmetCriteria);
            return true;
        }
        log.warn("T2-EI slice 1b: required subgoal {} exhausted its retry budget ({}/{}, budget = unmet criteria) — giving up",
                subGoalId, used, unmetCriteria);
        return false;
    }

    @Override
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

    @Override
    public Signals afterGiveUp(StrategyView cycle) {
        return replan(cycle, "exhaustion-recovery");
    }

    /** A merge is progress: every streak starts again, and every retry budget is refreshed. */
    @Override
    public void merged() {
        restore(null);
    }

    @Override
    public Counters counters() {
        return new Counters(consecutiveZeroWorkCycles, consecutivePlannerEmptyOutputCycles,
                consecutiveStagnatingCyclesWithoutMerge, consecutiveSubgoalExhaustionsWithoutMerge,
                new TreeMap<>(subgoalRetryCount));
    }

    @Override
    public void restore(Counters counters) {
        consecutiveZeroWorkCycles = counters == null ? 0 : counters.consecutiveZeroWorkCycles();
        consecutivePlannerEmptyOutputCycles = counters == null ? 0 : counters.consecutivePlannerEmptyOutputCycles();
        consecutiveStagnatingCyclesWithoutMerge = counters == null ? 0 : counters.consecutiveStagnatingCyclesWithoutMerge();
        consecutiveSubgoalExhaustionsWithoutMerge = counters == null ? 0 : counters.consecutiveSubgoalExhaustionsWithoutMerge();
        subgoalRetryCount.clear();
        if (counters != null && counters.subgoalRetryCount() != null) subgoalRetryCount.putAll(counters.subgoalRetryCount());
    }
}
