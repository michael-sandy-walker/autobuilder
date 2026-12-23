package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.goal.ProposalGoal;
import com.walpro.autobuilder.run.CycleContextData;

import java.util.List;
import java.util.Set;

import com.walpro.autobuilder.run.ExecutionAgent;
/**
 * T4-MF: runs a cycle with the configured {@link ExecutionStrategy}, and is the one place a role is run.
 *
 * <p>What holds for every strategy is here: a role runs only if it is one of this run's agents, through its
 * versioned capability contract ({@link AgentCapabilityExecutor}), with every model call it makes attributed to the
 * role and cycle (T5-R). Which roles run, in what order, and when the cycle ends is the strategy's.
 */
public class ExecutionEngine {

    private final List<ExecutionAgent> agents;
    private final ExecutionStrategy strategy;
    private final ExecutionEligibilityExplainer eligibility;
    private final GoalTree goalTree;
    private final AgentCapabilityExecutor capabilityExecutor = new AgentCapabilityExecutor();

    public ExecutionEngine(List<ExecutionAgent> agents, ExecutionStrategy strategy,
                           ExecutionEligibilityExplainer eligibility) {
        this(agents, strategy, eligibility, null);
    }

    /** @param goalTree where the subgoal a proposal was made for is found; null where no role judges proposals */
    public ExecutionEngine(List<ExecutionAgent> agents, ExecutionStrategy strategy,
                           ExecutionEligibilityExplainer eligibility, GoalTree goalTree) {
        this.goalTree = goalTree;
        this.agents = List.copyOf(agents);
        this.strategy = strategy;
        this.eligibility = eligibility;
    }

    public CycleContextData runCycle(CycleContextData context) {
        return strategy.runCycle(context, this);
    }

    /** Lets the strategy close the cycle; see {@link ExecutionStrategy#endCycle}. */
    public CycleContextData endCycle(CycleContextData context, boolean ran) {
        return strategy.endCycle(context, ran);
    }

    /** The agents a strategy chooses from. */
    public List<ExecutionAgent> agents() {
        return agents;
    }

    /** The roles that work on a proposal already made, not on the subgoal the planner made current. */
    private static final Set<String> ON_A_PROPOSAL = Set.of("evaluation", "merge");

    /**
     * Runs one of this run's agents; the model calls it makes are attributed to its role and the cycle. A role that works
     * on a proposal is given the cycle about the subgoal the proposal names.
     */
    public CycleContextData run(ExecutionAgent agent, CycleContextData context) {
        if (!agents.contains(agent)) {
            throw new IllegalArgumentException("Not an agent of this run: " + agent.role());
        }
        try (var ignored = LlmCallContext.scope(agent.role(), context.cycleName())) {
            return capabilityExecutor.execute(agent, goalTree != null && ON_A_PROPOSAL.contains(agent.role())
                    ? ProposalGoal.of(context, goalTree) : context);
        }
    }

    /**
     * Runs one role outside the strategy's choice (the merge of an accepted mutation after the cycle), when it is
     * eligible now. Not counted against the strategy's one execution per role.
     */
    public CycleContextData tryExecuteRole(String role, CycleContextData context) {
        if (context == null || role == null) return context;
        ExecutionAgent agent = agents.stream()
                .filter(a -> a.role() != null && a.role().equalsIgnoreCase(role))
                .findFirst()
                .orElse(null);
        if (agent == null || !eligibility.canExecute(agent.role(), context)) return context;
        return run(agent, context);
    }
}
