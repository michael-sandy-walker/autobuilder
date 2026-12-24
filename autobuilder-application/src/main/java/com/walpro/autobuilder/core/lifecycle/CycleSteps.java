package com.walpro.autobuilder.core.lifecycle;

import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.core.build.BuildBlockGate;
import com.walpro.autobuilder.core.engine.Cycle;
import com.walpro.autobuilder.core.engine.CyclePlan;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.engine.ExecutionEngine;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.goal.ProposalGoal;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Holds the cycle's context while the engine drives it, and is the one place a step is carried out: by the coordinator
 * of the capability it names, with every model call attributed to that capability and the cycle (T5-R).
 */
public class CycleSteps {

    /** What works on a proposal already made, not on the subgoal the planner made current. */
    private static final Set<String> ON_A_PROPOSAL = Set.of("evaluation", "merge");

    private final Map<String, StepCoordinator> coordinators = new LinkedHashMap<>();
    private final ExecutionEngine engine;
    private final ExecutionEligibilityExplainer eligibility;
    private final GoalTree goalTree;
    private final BuildBlockGate buildBlockGate;

    /**
     * @param goalTree       where the subgoal a proposal was made for is found; null where nothing judges proposals
     * @param buildBlockGate raises the repair a broken build needs; null when the build is not checked
     */
    public CycleSteps(List<? extends StepCoordinator> coordinators, ExecutionEngine engine,
                      ExecutionEligibilityExplainer eligibility, GoalTree goalTree, BuildBlockGate buildBlockGate) {
        for (StepCoordinator coordinator : coordinators) {
            if (this.coordinators.put(coordinator.capability(), coordinator) != null) {
                throw new IllegalArgumentException("Two coordinators for " + coordinator.capability());
            }
        }
        this.engine = engine;
        this.eligibility = eligibility;
        this.goalTree = goalTree;
        this.buildBlockGate = buildBlockGate;
    }

    public CycleContextData runCycle(CycleContextData context) {
        var cycle = new InWork(context);
        engine.run(cycle);
        return cycle.context;
    }

    /** The end of every cycle; {@code ran} is false for one that ended before any step. */
    public CycleContextData endCycle(CycleContextData context, boolean ran) {
        var cycle = new InWork(context);
        engine.end(cycle, ran);
        return cycle.context;
    }

    /** One step outside the strategy's choice (the merge of an accepted mutation after the cycle), when it is eligible now. */
    public CycleContextData useWhenEligible(String capability, CycleContextData context) {
        if (context == null || !coordinators.containsKey(capability) || !eligibility.canExecute(capability, context)) return context;
        return carryOut(capability, context);
    }

    /** A step on a proposal is given the cycle about the subgoal the proposal names. */
    private CycleContextData carryOut(String capability, CycleContextData context) {
        try (var ignored = LlmCallContext.scope(capability, context.cycleName())) {
            return coordinators.get(capability).carryOut(goalTree != null && ON_A_PROPOSAL.contains(capability)
                    ? ProposalGoal.of(context, goalTree) : context);
        }
    }

    private final class InWork implements Cycle {
        private CycleContextData context;

        InWork(CycleContextData context) {
            this.context = context;
        }

        @Override
        public StrategyView view() {
            return context;
        }

        @Override
        public Set<String> capabilities() {
            return coordinators.keySet();
        }

        @Override
        public void open(CyclePlan.Opening opening) {
            context = context.with(opening.signals()).withDeliberationResult(opening.deliberation());
        }

        /**
         * T1-DT: while the build is broken a goal to repair it exists before anything is chosen, or nothing would be
         * eligible and the cycle would end without progress. T2-EF: the same for a defect that dominates the failures of
         * the run's proposals.
         */
        @Override
        public void prepare() {
            if (buildBlockGate == null || context.merged() || DerivedFacts.goalExhausted(context)
                    || DerivedFacts.systemPaused(context)) return;
            buildBlockGate.ensureBuildFixSubgoalExists(context);
            buildBlockGate.ensureRecurringDefectRedirection(context);
        }

        @Override
        public void use(String capability) {
            context = carryOut(capability, context);
        }

        @Override
        public void carry(Signals signals) {
            context = context.with(signals);
        }
    }
}
