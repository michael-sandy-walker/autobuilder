package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.StrategyView;
import lombok.extern.slf4j.Slf4j;

/**
 * T4-MF: drives a cycle by the configured {@link ExecutionStrategy}: asks it for a step, has the step carried out, shows
 * it what came of it, until it ends the cycle. It knows neither what a capability does nor why the strategy chose it.
 *
 * <p>What holds for every strategy is here: a halted run takes no step, and a step names a capability the run has.
 */
@Slf4j
public class ExecutionEngine {

    private final ExecutionStrategy strategy;

    public ExecutionEngine(ExecutionStrategy strategy) {
        this.strategy = strategy;
    }

    public void run(Cycle cycle) {
        // T1-DL: nothing is chosen in a run that is halted already.
        if (DerivedFacts.goalExhausted(cycle.view()) || DerivedFacts.systemPaused(cycle.view())) {
            log.info("Skipping deliberation: halt signal already present in context (GOAL_EXHAUSTED/SYSTEM_PAUSED).");
            return;
        }
        CyclePlan plan = strategy.begin(cycle.view(), cycle.capabilities());
        cycle.open(plan.opening());
        cycle.prepare();
        while (plan.next(cycle.view()) instanceof Step.Use step) {
            if (!cycle.capabilities().contains(step.capability())) {
                throw new IllegalArgumentException("Not a capability of this run: " + step.capability());
            }
            StrategyView before = cycle.view();
            cycle.use(step.capability());
            cycle.carry(plan.observe(step.capability(), before, cycle.view()));
        }
    }

    /** Lets the strategy bring what it carries to the next cycle up to date; see {@link ExecutionStrategy#endCycle}. */
    public void end(Cycle cycle, boolean ran) {
        cycle.carry(strategy.endCycle(cycle.view(), ran));
    }
}
