package com.walpro.autobuilder.config;

import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.engine.AdaptiveContinuation;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.core.build.BuildBlockGate;
import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
import com.walpro.autobuilder.core.service.RunSettings;
import org.springframework.beans.factory.ObjectProvider;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.engine.ExecutionEngine;
import com.walpro.autobuilder.core.engine.ExecutionStrategy;
import com.walpro.autobuilder.core.engine.SignalAging;
import com.walpro.autobuilder.core.engine.WorkflowStrategy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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

    /** The default strategy's other half; another strategy brings its own, on the same name. */
    @Bean
    @ConditionalOnProperty(name = "autobuilder.engine.strategy", havingValue = "adaptive", matchIfMissing = true)
    public AdaptiveContinuation adaptiveContinuation(RunSettings settings) {
        return new AdaptiveContinuation(settings);
    }

    /** The plain workflow, both halves in one; see {@link WorkflowStrategy}. */
    @Bean
    @ConditionalOnProperty(name = "autobuilder.engine.strategy", havingValue = "workflow")
    public WorkflowStrategy workflowStrategy(ExecutionEligibilityExplainer executionEligibilityExplainer, RunSettings settings,
                                             @Value("${autobuilder.engine.workflow.cycles-per-subgoal:5}") int cyclesPerSubgoal) {
        return new WorkflowStrategy(executionEligibilityExplainer, cyclesPerSubgoal, settings.maxSubgoalExhaustions(),
                settings.zeroWorkLimit());
    }

    @Bean
    public ExecutionEngine executionEngine(ExecutionStrategy executionStrategy) {
        return new ExecutionEngine(executionStrategy);
    }

    /** Every {@link StepCoordinator} bean there is; the log names what a run could use and the strategy that chooses. */
    @Bean
    public CycleSteps cycleSteps(List<StepCoordinator> coordinators, ExecutionEngine executionEngine,
                                 ExecutionStrategy executionStrategy, ExecutionEligibilityExplainer executionEligibilityExplainer,
                                 com.walpro.autobuilder.goal.GoalTree goalTree, ObjectProvider<BuildBlockGate> buildBlockGate) {
        log.info("Capabilities of a cycle: {}; strategy: {}", coordinators.stream().map(StepCoordinator::capability).sorted().toList(),
                executionStrategy.getClass().getSimpleName());
        return new CycleSteps(coordinators, executionEngine, executionEligibilityExplainer, goalTree, buildBlockGate.getIfAvailable());
    }
}
