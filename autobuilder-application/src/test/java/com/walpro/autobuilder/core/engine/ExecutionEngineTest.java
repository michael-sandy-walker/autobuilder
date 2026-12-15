package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.SignalType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.ExecutionAgent;
/**
 * T4-MF: a strategy other than the adaptive one runs through the same engine and its checks -- the one place a role
 * is run, whichever strategy chose it.
 */
class ExecutionEngineTest {

    /** Records the role each run saw as its model-call attribution. */
    private final List<String> attributedRoles = new ArrayList<>();

    private ExecutionAgent agent(String role) {
        return new ExecutionAgent() {
            @Override public CycleContextData execute(CycleContextData context) {
                attributedRoles.add(LlmCallContext.currentRole());
                return context;
            }
            @Override public String name() { return role; }
            @Override public String role() { return role; }
            @Override public Set<SignalType> getSupportedSignals() { return Set.of(); }
        };
    }

    /** The smallest other strategy: every agent once, in the order the run lists them. */
    private static final ExecutionStrategy IN_LISTED_ORDER = (context, roles) -> {
        CycleContextData out = context;
        for (ExecutionAgent agent : roles.agents()) out = roles.run(agent, out);
        return out;
    };

    private static CycleContextData cycle() {
        return CycleContextData.builder().currentGoalId("goal-1").cycleName("cycle-1").build();
    }

    @Test
    void anotherStrategyRunsItsRolesThroughTheEngine_eachAttributedToItsRole() {
        List<ExecutionAgent> agents = List.of(agent("planner"), agent("evolution"), agent("evaluation"), agent("merge"));
        ExecutionEngine engine = new ExecutionEngine(agents, IN_LISTED_ORDER, mock(ExecutionEligibilityExplainer.class));

        engine.runCycle(cycle());

        assertThat(attributedRoles).containsExactly("planner", "evolution", "evaluation", "merge");
    }

    @Test
    void aStrategyCannotRunAnAgentTheRunDoesNotHave() {
        ExecutionAgent stranger = agent("evolution");
        ExecutionStrategy runsAStranger = (context, roles) -> roles.run(stranger, context);
        ExecutionEngine engine = new ExecutionEngine(List.of(agent("evolution")), runsAStranger,
                mock(ExecutionEligibilityExplainer.class));

        assertThatThrownBy(() -> engine.runCycle(cycle()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Not an agent of this run");
        assertThat(attributedRoles).isEmpty();
    }

    @Test
    void aRoleRunOutsideTheStrategyRunsOnlyWhenEligible() {
        ExecutionEligibilityExplainer eligibility = mock(ExecutionEligibilityExplainer.class);
        when(eligibility.canExecute(eq("merge"), any())).thenReturn(false, true);
        ExecutionEngine engine = new ExecutionEngine(List.of(agent("merge")), IN_LISTED_ORDER, eligibility);

        engine.tryExecuteRole("merge", cycle());
        assertThat(attributedRoles).isEmpty();

        engine.tryExecuteRole("merge", cycle());
        assertThat(attributedRoles).containsExactly("merge");
    }
}
