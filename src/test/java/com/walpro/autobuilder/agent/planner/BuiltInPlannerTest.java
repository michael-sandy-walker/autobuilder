package com.walpro.autobuilder.agent.planner;

import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.agent.shared.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.agent.shared.LLMResponseResult;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.protocol.planner.SystemCapabilityManifest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-ME planner role: the built-in asks the model with the request's sections and answers in the contract's terms. */
@ExtendWith(MockitoExtension.class)
class BuiltInPlannerTest {

    @Mock private LLMClient llmClient;
    @Mock private LLMAgentProtocolInvoker invoker;
    @Mock private SystemCapabilityManifest manifest;

    private static final PlanningCapability.Request REQUEST = new PlanningCapability.Request("goal", "scope",
            List.of(new PlanningCapability.Section("work", "the work"), new PlanningCapability.Section("briefing", "background")),
            "cycle-1");

    private PlanningCapability.Answer answer(LLMResponseResult<PlannerOutcome> result) {
        when(manifest.render()).thenReturn("CAPABILITIES");
        when(invoker.<PlannerOutcome>callWithValidation(eq(llmClient), anyString(), anyString(), any(), any()))
                .thenReturn(result);
        var planner = new BuiltInPlanner(llmClient, invoker, manifest);
        return ((CapabilityResult.Success<PlanningCapability.Answer>) planner.execute(REQUEST, null)).output();
    }

    @Test
    void theModelIsAskedWithTheJoinedSectionsAndTheCapabilityManifest() {
        answer(LLMResponseResult.success(new PlannerOutcome(false, List.of(), List.of(), null, null, null), "raw"));

        verify(invoker).callWithValidation(eq(llmClient),
                org.mockito.ArgumentMatchers.endsWith("\n\nCAPABILITIES"),
                eq("the work\n\nbackground"), any(), any());
    }

    @Test
    void anUpdatedOutcomeIsAPlanWithEachGoalsCriteria() {
        var outcome = new PlannerOutcome(true, List.of("A", "B"), List.of("goal-1"), "ok",
                Map.of("A", List.of("a holds")), "why", List.of("goal-2"));

        var answer = answer(LLMResponseResult.success(outcome, "raw"));

        assertThat(answer).isEqualTo(new PlanningCapability.Plan(
                List.of(new PlanningCapability.ProposedGoal("A", List.of("a holds")),
                        new PlanningCapability.ProposedGoal("B", List.of())),
                List.of("goal-1"), List.of("goal-2"), "why", "ok", "raw"));
    }

    @Test
    void anOutcomeThatOpensNoBlockIsNothingToPlan() {
        var answer = answer(LLMResponseResult.success(
                new PlannerOutcome(false, List.of(), List.of(), "Goal complete.", null, null), "Message: Goal complete."));

        assertThat(answer).isEqualTo(new PlanningCapability.NothingToPlan("Goal complete.", "Message: Goal complete."));
    }

    @Test
    void anInvalidReplyIsUnusable() {
        var answer = answer(LLMResponseResult.failure("raw", "bad format"));

        assertThat(answer).isEqualTo(new PlanningCapability.Unusable("bad format", "raw"));
    }
}
