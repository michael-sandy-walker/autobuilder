package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.ParticipationWindows;
import com.walpro.autobuilder.run.RequestChannel;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * T4-MF: the plain workflow. Every cycle goes through the same steps in the same order, leaving out those there is
 * nothing for: plan when no subgoal is in work, change, judge the change, merge what was accepted. A subgoal gets a fixed
 * number of cycles; still open after them, it is given up.
 *
 * <p>It carries no signals: what the capabilities ask for in a cycle is gone at the start of the next. So a run of it
 * shows what the adaptive strategy's signals add. It is both halves of a strategy, since they share the one thing it
 * counts.
 */
@Slf4j
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the cycles each subgoal has used and the give-ups and idle cycles in a row; captured and restored with the "
                + "run's brakes (\"runBrakes\"); the subgoal worked on is this cycle's")
public class WorkflowStrategy implements ExecutionStrategy, Continuation {

    static final String NOTHING_TO_DO = "workflow-nothing-to-do";

    /** The merge comes first for a change accepted in an earlier cycle: no new one is made while it waits. */
    private static final List<String> ORDER = List.of("merge", "planner", "evolution", "evaluation", "merge");

    private final ExecutionEligibilityExplainer eligibility;
    private final int cyclesPerSubgoal;
    private final int maxGiveUps;
    private final int idleLimit;

    private final Map<String, Integer> cyclesUsed = new HashMap<>();
    private int giveUpsInARow;
    private int idleCycles;

    /** The subgoal this cycle changed or merged something for; null while there is none. */
    private String workedOn;

    /**
     * @param cyclesPerSubgoal how many cycles may work on a subgoal before it is given up
     * @param maxGiveUps       how many give-ups in a row, with no merge between them, stop the run
     * @param idleLimit        how many cycles in a row that work on nothing stop the run
     */
    public WorkflowStrategy(ExecutionEligibilityExplainer eligibility, int cyclesPerSubgoal, int maxGiveUps, int idleLimit) {
        this.eligibility = eligibility;
        this.cyclesPerSubgoal = cyclesPerSubgoal;
        this.maxGiveUps = maxGiveUps;
        this.idleLimit = idleLimit;
    }

    // ---- inside a cycle --------------------------------------------------------------------------------------

    @Override
    public Signals startCycle(StrategyView cycle) {
        return new Signals(RequestChannel.empty(), ParticipationWindows.empty());
    }

    /** A subgoal whose cycles are used up is reported exhausted, and nothing else is done in the cycle. */
    @Override
    public CyclePlan begin(StrategyView cycle, Set<String> capabilities) {
        workedOn = null;
        String subGoal = cycle.currentSubGoalId();
        boolean usedUp = subGoal != null && cyclesUsed.getOrDefault(subGoal, 0) >= cyclesPerSubgoal;
        if (!usedUp) return new Steps(cycle.signals(), ORDER.stream().filter(capabilities::contains).iterator());
        log.info("Workflow: {} cycles worked on subgoal {} and it is still open.", cyclesUsed.remove(subGoal), subGoal);
        return new Steps(cycle.signals().issue(ChannelRequest.of(BasicSignals.SUBGOAL_EXHAUSTED, 1.0, "workflow", null)),
                List.<String>of().iterator());
    }

    private final class Steps implements CyclePlan {
        private final Signals signals;
        private final Iterator<String> left;

        Steps(Signals signals, Iterator<String> left) {
            this.signals = signals;
            this.left = left;
        }

        @Override
        public Opening opening() {
            return new Opening(signals, DeliberationResult.noop("The workflow does not deliberate."));
        }

        @Override
        public Step next(StrategyView cycle) {
            if (cycle.merged() || DerivedFacts.goalExhausted(cycle) || DerivedFacts.systemPaused(cycle)) {
                return new Step.EndCycle("merged or halted");
            }
            while (left.hasNext()) {
                String capability = left.next();
                if (!isDue(capability, cycle)) continue;
                if (!capability.equals("planner")) workedOn = cycle.currentSubGoalId();
                log.info("Workflow: next step {}", capability);
                return new Step.Use(capability);
            }
            return new Step.EndCycle("every step was taken or had nothing to do");
        }
    }

    /** The planner adds subgoals only when none is left, so it is asked only then. */
    private boolean isDue(String capability, StrategyView cycle) {
        if (!eligibility.isPossible(capability, cycle)) return false;
        return !capability.equals("planner")
                || cycle.currentSubGoalId() == null || cycle.currentSubGoalId().equals(cycle.currentGoalId());
    }

    /** Every cycle that worked on a subgoal counts, merged or not, unless the subgoal was finished by it. */
    @Override
    public Signals endCycle(StrategyView cycle, boolean ran) {
        if (ran && workedOn != null) {
            if (cycle.subgoalPromoted()) cyclesUsed.remove(workedOn);
            else cyclesUsed.merge(workedOn, 1, Integer::sum);
        }
        return cycle.signals();
    }

    // ---- between cycles --------------------------------------------------------------------------------------

    @Override
    public Optional<Stop> afterCycle(StrategyView cycle) {
        boolean reportedExhausted = cycle.hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED);
        idleCycles = workedOn != null || cycle.merged() || cycle.subgoalPromoted() || reportedExhausted ? 0 : idleCycles + 1;
        if (idleCycles < idleLimit) return Optional.empty();
        return Optional.of(Stop.unlessWorkIsFinished(NOTHING_TO_DO, true, idleCycles, "Workflow: " + idleCycles
                + " cycles in a row found nothing to work on, and no finished work was found. Pausing for review."));
    }

    /** The count of cycles is the only answer to stagnation. */
    @Override
    public Recovery afterStagnatingCycle(StrategyView cycle) {
        return new Recovery(Optional.empty(), false, cycle.signals());
    }

    @Override
    public void rescued(Stop stop) {
        idleCycles = 0;
    }

    @Override
    public void subgoalFulfilled() {
    }

    @Override
    public void merged() {
        giveUpsInARow = 0;
    }

    @Override
    public boolean postponeGiveUp(String subGoalId, int postponedSoFar) {
        return false;
    }

    @Override
    public boolean mayRestructure() {
        return false;
    }

    @Override
    public void restructured() {
        throw new IllegalStateException("The workflow does not restructure a subgoal.");
    }

    /** Its cycles were its retries. */
    @Override
    public boolean retry(String subGoalId, int unmetCriteria) {
        return false;
    }

    @Override
    public GiveUp givenUp(String subGoalId) {
        giveUpsInARow++;
        cyclesUsed.remove(subGoalId);
        log.warn("Workflow: giving up subgoal {} ({} of {} in a row without a merge).", subGoalId, giveUpsInARow, maxGiveUps);
        return new GiveUp(giveUpsInARow, giveUpsInARow >= maxGiveUps);
    }

    @Override
    public Signals afterGiveUp(StrategyView cycle) {
        return cycle.signals();
    }

    @Override
    public Counters counters() {
        return new Counters(idleCycles, 0, 0, giveUpsInARow, new TreeMap<>(cyclesUsed));
    }

    @Override
    public void restore(Counters counters) {
        idleCycles = counters == null ? 0 : counters.consecutiveZeroWorkCycles();
        giveUpsInARow = counters == null ? 0 : counters.consecutiveSubgoalExhaustionsWithoutMerge();
        cyclesUsed.clear();
        if (counters != null && counters.subgoalRetryCount() != null) cyclesUsed.putAll(counters.subgoalRetryCount());
    }
}
