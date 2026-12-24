package com.walpro.autobuilder.config;

import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.engine.AdaptiveContinuation;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.engine.Continuation;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.engine.ExecutionStrategy;
import com.walpro.autobuilder.core.engine.SignalAging;
import com.walpro.autobuilder.core.engine.WorkflowStrategy;
import com.walpro.autobuilder.core.service.RunSettings;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.testsupport.Settings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Switching the strategy is one value, and it brings both halves. */
class StrategySelectionTest {

    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withUserConfiguration(AgentEngineConfig.class)
            .withBean(DeliberationService.class, () -> mock(DeliberationService.class))
            .withBean(DeliberationExecutionGate.class)
            .withBean(ExecutionEligibilityExplainer.class, () -> mock(ExecutionEligibilityExplainer.class))
            .withBean(SignalAging.class, () -> mock(SignalAging.class))
            .withBean(GoalTree.class, () -> mock(GoalTree.class))
            .withBean(RunSettings.class, Settings::defaults);

    @Test
    void theAdaptiveStrategyIsTheDefault() {
        application.run(context -> {
            assertThat(context.getBean(ExecutionStrategy.class)).isInstanceOf(AdaptiveExecutionStrategy.class);
            assertThat(context.getBean(Continuation.class)).isInstanceOf(AdaptiveContinuation.class);
        });
    }

    @Test
    void workflowBringsItsOwnContinuation() {
        application.withPropertyValues("autobuilder.engine.strategy=workflow").run(context -> {
            assertThat(context.getBean(ExecutionStrategy.class)).isInstanceOf(WorkflowStrategy.class);
            assertThat(context.getBean(Continuation.class)).isSameAs(context.getBean(ExecutionStrategy.class));
        });
    }

    @Test
    void anUnknownStrategyStopsTheStart() {
        application.withPropertyValues("autobuilder.engine.strategy=none-such")
                .run(context -> assertThat(context).hasFailed());
    }
}
