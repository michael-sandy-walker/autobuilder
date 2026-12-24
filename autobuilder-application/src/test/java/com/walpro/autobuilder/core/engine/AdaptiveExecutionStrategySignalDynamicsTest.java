package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.testsupport.CycleStepsOf;
import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.core.deliberation.DeliberationDecision;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.run.SignalType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
/**
 * T4-BZ-4: participation-window dynamics, numerically 1:1 with the stored-signal
 * reinforce/attenuate they replaced — progress re-grants the executed role's window
 * (+1.0 boost, capped), no progress shrinks it (x0.9). A stored ROLE_* twin from a recorded
 * state is absorbed into the window on the first write (migration bridge). The old
 * weak-signal exploration nudge was deleted with the fitness arithmetic (jitter's sibling).
 */
class AdaptiveExecutionStrategySignalDynamicsTest {

    @Mock
    DeliberationService deliberationService;

    @Mock
    ExecutionEligibilityExplainer executionEligibilityExplainer;

    private final DeliberationExecutionGate deliberationExecutionGate = new DeliberationExecutionGate();

    @BeforeEach
    void initMocks() {
        MockitoAnnotations.openMocks(this);
    }

    @Test
    void runCycle_withNoProgress_shrinksRoleWindow() {
        CycleContextData ctx = CycleContextData.builder().build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"));

        StepCoordinator idleAgent = new StepCoordinator() {
            @Override public String capability() { return "evolution"; }

            @Override
            public CycleContextData carryOut(CycleContextData context) {
                return context; // no progress
            }

        };

        CycleSteps engine = CycleStepsOf.strategy(List.of(idleAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));
        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);

        CycleContextData after = engine.runCycle(ctx);

        // The window shrank by the old attenuation factor.
        assertThat(after.windowBoost("evolution")).isEqualTo(1.0 * 0.9);
    }

    @Test
    void runCycle_withProgress_regrantsRoleWindow_byPlusOne() {
        CycleContextData ctx = CycleContextData.builder().build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.4, 0.1, "test"));

        SignalType progressMarker = SignalType.of("TEST_PROGRESS_MARKER");

        StepCoordinator progressAgent = new StepCoordinator() {
            @Override public String capability() { return "evolution"; }

            @Override
            public CycleContextData carryOut(CycleContextData context) {
                // Make "progress" visible to hasProgressed(): open a request
                return context.issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(
                        progressMarker, 1.0, "test", null));
            }

        };

        CycleSteps engine = CycleStepsOf.strategy(List.of(progressAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));
        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);

        CycleContextData after = engine.runCycle(ctx);

        // Re-grant adds the old SUCCESS_REINFORCE (=1.0) to the window's boost.
        assertThat(after.windowBoost("evolution")).isEqualTo(0.4 + 1.0);
        assertThat(after.hasOpenRequest(progressMarker)).isTrue();
    }
}
