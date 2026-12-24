package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.engine.Stop;
import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalProgression;
import com.walpro.autobuilder.run.CycleContextData;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Each stop that holds whichever strategy runs, given the state that triggers it -- no service, no cycle. */
class StopPolicyTest {

    private final GoalProgression progression = mock(GoalProgression.class);
    private final StuckLayer stuck = mock(StuckLayer.class);
    private final com.walpro.autobuilder.client.LlmCircuitBreaker breaker = mock(com.walpro.autobuilder.client.LlmCircuitBreaker.class);
    private final com.walpro.autobuilder.build.TreeCompiler compiler = mock(com.walpro.autobuilder.build.TreeCompiler.class);
    private final com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService criteria =
            mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
    private final StopPolicy policy = new StopPolicy(progression, stuck, breaker, compiler, criteria);

    /** The reason, whether the goal is exhausted, the streak; the explanation is for a person. */
    private static String brief(Optional<Stop> stop) {
        return stop.map(s -> s.reason() + " " + s.exhausts() + " " + s.streak() + " " + s.lastLook()).orElse("none");
    }

    @Test
    void aWithdrawnVerifierPausesWithoutGivingTheGoalUp_andOnlyWhileItIsWithdrawn() {
        var context = CycleContextData.builder().cycleName("c").build();
        when(compiler.withheld()).thenReturn(Optional.of("verification is REVOKED in the project journal"));
        assertThat(brief(policy.checkWithdrawn(context))).isEqualTo(StopPolicy.VERIFIER_WITHDRAWN + " false 1 false");
        assertThat(policy.checkWithdrawn(context.withPausedReason("user-pause"))).isEmpty();

        when(compiler.withheld()).thenReturn(Optional.empty());
        assertThat(policy.checkWithdrawn(context)).isEmpty();
        when(criteria.withheld()).thenReturn(Optional.of("criteria-judgement is SUSPENDED in the project journal"));
        assertThat(brief(policy.checkWithdrawn(context))).isEqualTo(StopPolicy.CRITERIA_JUDGE_WITHDRAWN + " false 1 false");
    }

    @Test
    void aWithdrawnTestWriterPausesTheRun_andTheWritingGoesOnOnceItIsAllowedAgain() {
        var context = CycleContextData.builder().cycleName("c").build();
        var derived = mock(com.walpro.autobuilder.goal.DerivedTests.class);
        policy.useDerivedTests(derived);
        when(derived.withheld()).thenReturn(Optional.of("test-writing is REVOKED in the project journal"));
        assertThat(brief(policy.checkWithdrawn(context))).isEqualTo(StopPolicy.DERIVED_TESTS_WITHDRAWN + " false 1 false");
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.DERIVED_TESTS_WITHDRAWN)).isFalse();
        org.mockito.Mockito.verify(derived, org.mockito.Mockito.never()).goOn();

        when(derived.withheld()).thenReturn(Optional.empty());
        assertThat(policy.checkWithdrawn(context)).isEmpty();
        org.mockito.Mockito.verify(derived).goOn();
    }

    @Test
    void aRequirementNoKeptTestAnswersHaltsUnlessTheGoalIsAlreadyExhausted() {
        when(progression.unanswerableAtClosure()).thenReturn(Optional.of("GET /x returns 200"));
        assertThat(brief(policy.unanswerableAtClosure(CycleContextData.builder().cycleName("c").build()))).isEqualTo(StopPolicy.UNANSWERABLE_HALT + " true 1 false");
        assertThat(policy.unanswerableAtClosure(CycleContextData.builder().cycleName("c")
                .goalExhaustedReason("exhaustion-runaway").build())).isEmpty();
    }

    @Test
    void anUnresolvedDiagnosisPausesWithoutExhaustingAndIsTakenEvenWhenTheCycleAlreadyPauses() {
        when(stuck.takePauseRequest()).thenReturn(Optional.of("diagnosis-request-unresolved"));
        assertThat(brief(policy.unresolvedDiagnosis(CycleContextData.builder().cycleName("c").build()))).isEqualTo("diagnosis-request-unresolved" + " false 1 false");

        assertThat(policy.unresolvedDiagnosis(CycleContextData.builder().cycleName("c")
                .pausedReason("user-pause").build())).isEmpty();
        verify(stuck, org.mockito.Mockito.times(2)).takePauseRequest();
    }

    @Test
    void aBreakerPauseLiftsOnlyOnceTheBreakerIsClosedAgain() {
        var paused = CycleContextData.builder().cycleName("c").pausedReason(StopPolicy.LLM_BREAKER_PAUSE_REASON).build();
        when(breaker.isOpen()).thenReturn(true);
        assertThat(policy.breakerCooldownOver(paused)).isFalse();
        assertThat(policy.breakerOpen()).contains(StopPolicy.LLM_BREAKER_PAUSE_REASON);
        when(breaker.isOpen()).thenReturn(false);
        assertThat(policy.breakerCooldownOver(paused)).isTrue();
        assertThat(policy.breakerOpen()).isEmpty();
        assertThat(policy.breakerCooldownOver(paused.withPausedReason("user-pause"))).as("a person's pause stays").isFalse();
    }

    @Test
    void onlyHaltsThatJudgeThePathMayBeAnsweredByARewind() {
        assertThat(policy.rewindsInsteadOfHalting("stagnation-runaway")).isTrue();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.ROOT_EXHAUSTION)).isTrue();
        assertThat(policy.rewindsInsteadOfHalting("user-pause")).isFalse();
        assertThat(policy.rewindsInsteadOfHalting("diagnosis-request-unresolved")).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.UNANSWERABLE_HALT)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.VERIFIER_WITHDRAWN)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(StopPolicy.LLM_BREAKER_PAUSE_REASON)).isFalse();
        assertThat(policy.rewindsInsteadOfHalting(null)).isFalse();
    }
}
