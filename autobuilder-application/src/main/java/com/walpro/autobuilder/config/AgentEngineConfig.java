package com.walpro.autobuilder.config;

import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.run.ExecutionAgent;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.engine.ExecutionEngine;
import com.walpro.autobuilder.core.engine.ExecutionStrategy;
import com.walpro.autobuilder.core.engine.SignalAging;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Slf4j
@Configuration
public class AgentEngineConfig {

    /**
     * T4-MF: the default strategy. Another {@link ExecutionStrategy} is chosen by name with
     * {@code autobuilder.engine.strategy}, its bean conditional on that name as this one is on "adaptive".
     */
    @Bean
    @ConditionalOnProperty(name = "autobuilder.engine.strategy", havingValue = "adaptive", matchIfMissing = true)
    public AdaptiveExecutionStrategy adaptiveExecutionStrategy(
            DeliberationService deliberationService,
            DeliberationExecutionGate deliberationExecutionGate,
            ExecutionEligibilityExplainer executionEligibilityExplainer,
            SignalAging signalAging
    ) {
        return new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer,
                signalAging);
    }

    /**
     * The engine runs every {@link ExecutionAgent} bean there is; the log names the agents a run had and the
     * strategy that chooses among them.
     */
    @Bean
    public ExecutionEngine executionEngine(
            List<ExecutionAgent> executionAgents,
            ExecutionStrategy executionStrategy,
            ExecutionEligibilityExplainer executionEligibilityExplainer,
            com.walpro.autobuilder.goal.GoalTree goalTree
    ) {
        log.info("Execution agents: {}; strategy: {}", executionAgents.stream().map(ExecutionAgent::role).sorted().toList(),
                executionStrategy.getClass().getSimpleName());
        return new ExecutionEngine(executionAgents, executionStrategy, executionEligibilityExplainer, goalTree);
    }
}
