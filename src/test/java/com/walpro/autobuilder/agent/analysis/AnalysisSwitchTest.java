package com.walpro.autobuilder.agent.analysis;

import com.walpro.autobuilder.core.grounding.SymbolGroundingService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.SubgoalAdoption;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The analysis on/off switch: the engine runs every agent bean, so the agent takes part exactly when it is a bean. */
class AnalysisSwitchTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(AnalysisLLMAdapter.class, () -> mock(AnalysisLLMAdapter.class))
            .withBean(GoalPlannerService.class, () -> mock(GoalPlannerService.class))
            .withBean(SubgoalAdoption.class, () -> mock(SubgoalAdoption.class))
            .withBean(SymbolGroundingService.class, () -> mock(SymbolGroundingService.class))
            .withUserConfiguration(AnalysisAgent.class);

    @Test
    void analysisTakesPartUnlessSwitchedOff() {
        runner.run(context -> assertThat(context).hasSingleBean(AnalysisAgent.class));
        runner.withPropertyValues("autobuilder.analysis.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(AnalysisAgent.class));
        runner.withPropertyValues("autobuilder.analysis.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(AnalysisAgent.class));
    }
}
