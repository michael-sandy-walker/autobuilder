package com.walpro.autobuilder.agent.interpretation;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.evaluation.InterpretationOutcome;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.graph.core.ArtifactEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
/** T4-ME interpretation role: the host briefs an interpreter it can swap, and reads its advice back. */
class InterpretationHostTest {

    @Mock
    private LLMAgentProtocolInvoker protocolInvoker;

    @Mock
    private com.walpro.autobuilder.client.LLMClient llmClient;

    private InterpretationHost adapter;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        adapter = new InterpretationHost(new BuiltInInterpreter(llmClient, protocolInvoker), CapabilityRunner.unrecorded());
    }

    @Test
    void interpret_successfulLLMResponse_returnsOutcome() {
        InterpretationOutcome expected = new InterpretationOutcome(
                "APPLIED",
                "Stagnation detected.",
                "Inject REPLAN_REQUESTED.",
                List.of(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 0.8, "interpretation", ChannelRequest.horizonFromDecay(0.8, 0.05)))
        );

        when(protocolInvoker.callWithValidation(any(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.success(expected, "raw response text"));

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                
                .build();

        InterpretationOutcome result = adapter.interpret(ctx, List.of());

        assertThat(result.status()).isEqualTo("APPLIED");
        assertThat(result.summary()).isEqualTo("Stagnation detected.");
        assertThat(result.proposedRequests()).hasSize(1);
        assertThat(result.proposedRequests().get(0).kind()).isEqualTo(BasicSignals.REPLAN_REQUESTED);
    }

    @Test
    void interpret_invalidLLMResponse_returnsNoop() {
        when(protocolInvoker.callWithValidation(any(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.failure("garbled output", "missing Status line"));

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-1")
                
                .build();

        InterpretationOutcome result = adapter.interpret(ctx, List.of());

        assertThat(result.status()).isEqualTo("NOOP");
        assertThat(result.proposedRequests()).isEmpty();
    }

    @Test
    void interpret_forwardsContextAndArtifactsToInvoker() {
        InterpretationOutcome expected = new InterpretationOutcome("NOOP", "Nothing notable.", "", List.of());

        when(protocolInvoker.callWithValidation(any(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.success(expected, "raw"));

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("goal-2")
                
                .build();

        List<ArtifactEntity> artifacts = List.of(
                new ArtifactEntity("a1", "planner_outcome", null, "some planner content", null),
                new ArtifactEntity("a2", "evaluation_payload", null, "some eval content", null)
        );

        adapter.interpret(ctx, artifacts);

        // The invoker must be called exactly once regardless of artifact count
        org.mockito.Mockito.verify(protocolInvoker).callWithValidation(any(), any(), any(), any(), any());
    }

    /** An interpreter a test writes: it answers with what it is given and keeps the requests it was asked. */
    private static final class ScriptedInterpreter implements com.walpro.autobuilder.capability.api.InterpretationCapability {
        final List<Request> asked = new java.util.ArrayList<>();
        final Answer answer;
        final java.util.Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts;

        ScriptedInterpreter(Answer answer, java.util.Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts) {
            this.answer = answer;
            this.contracts = contracts;
        }

        @Override
        public com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor descriptor() {
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor(
                    new com.walpro.autobuilder.kernel.domain.capability.CapabilityReference(
                            new com.walpro.autobuilder.kernel.domain.capability.CapabilityId("test", "interpreter"),
                            new com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion("1")),
                    "scripted interpreter", java.util.Set.of(), java.util.Set.of(), contracts, java.util.Set.of());
        }

        @Override
        public com.walpro.autobuilder.kernel.domain.capability.CapabilityResult<Answer> execute(
                Request request, com.walpro.autobuilder.capability.api.ExecutionContext context) {
            asked.add(request);
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityResult.Success<>(answer, List.of(), java.util.Map.of());
        }
    }

    @Test
    void aSwappedInterpretersProposalsReachTheLoopWithTheHostsUrgency() {
        var advice = new com.walpro.autobuilder.capability.api.InterpretationCapability.Advice("APPLIED", "s", "d",
                List.of(com.walpro.autobuilder.capability.api.InterpretationCapability.Proposal.LOW_CONFIDENCE,
                        com.walpro.autobuilder.capability.api.InterpretationCapability.Proposal.DIVERGENCE_REQUEST),
                "Signal: LOW_CONFIDENCE\nSignal: DIVERGENCE_REQUEST");
        var interpreter = new ScriptedInterpreter(advice,
                java.util.Set.of(com.walpro.autobuilder.capability.api.InterpretationCapability.CONTRACT));
        CycleContextData ctx = CycleContextData.builder().cycleName("cycle-9").currentGoalId("goal-1")
                .currentGoalDescription("root").build();
        List<ArtifactEntity> artifacts = List.of(new ArtifactEntity("a1", "planner_outcome", null, "planned", null));

        InterpretationOutcome result = new InterpretationHost(interpreter, CapabilityRunner.unrecorded()).interpret(ctx, artifacts);

        var request = interpreter.asked.get(0);
        assertThat(request.goal()).isEqualTo("root");
        assertThat(request.cycle()).isEqualTo("cycle-9");
        assertThat(InterpretationHost.prompt(request.evidence()))
                .isEqualTo(com.walpro.autobuilder.protocol.interpretation.InterpretationProtocolContract.getUserPrompt(ctx, artifacts));
        assertThat(result).isEqualTo(new com.walpro.autobuilder.protocol.interpretation.InterpretationResponseParser()
                .parse("Status: APPLIED\nSummary: s\nDirectives: d\nSignal: LOW_CONFIDENCE\nSignal: DIVERGENCE_REQUEST"));
    }

    @Test
    void anInterpreterThatDoesNotAnswerTheInterpretationContractIsRefused() {
        var other = new ScriptedInterpreter(null,
                java.util.Set.of(com.walpro.autobuilder.capability.api.PlanningCapability.CONTRACT));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new InterpretationHost(other, CapabilityRunner.unrecorded()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not answer the interpretation contract");
    }

    @Test
    void anInterpreterCannotChangeWhatItAnswered() {
        var proposals = new java.util.ArrayList<>(List.of(
                com.walpro.autobuilder.capability.api.InterpretationCapability.Proposal.REPLAN_REQUESTED));
        var advice = new com.walpro.autobuilder.capability.api.InterpretationCapability.Advice("APPLIED", "s", "", proposals, null);
        proposals.clear();
        assertThat(advice.proposals()).hasSize(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> advice.proposals().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
