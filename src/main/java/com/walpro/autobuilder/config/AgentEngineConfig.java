package com.walpro.autobuilder.config;

import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionEngine;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.core.engine.ExecutionAgent;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Slf4j
@Configuration
public class AgentEngineConfig {

    /**
     * The engine runs every {@link ExecutionAgent} bean there is. An agent leaves the cycle by not being a bean (the
     * analysis switch, {@code autobuilder.analysis.enabled}); the log names the agents a run had.
     */
    @Bean
    public AdaptiveExecutionEngine adaptiveExecutionEngine(
            List<ExecutionAgent> executionAgents,
            DeliberationService deliberationService,
            DeliberationExecutionGate deliberationExecutionGate,
            ExecutionEligibilityExplainer executionEligibilityExplainer
    ) {
        log.info("Execution agents: {}", executionAgents.stream().map(ExecutionAgent::role).sorted().toList());
        return new AdaptiveExecutionEngine(executionAgents, deliberationService, deliberationExecutionGate, executionEligibilityExplainer);
    }
}
