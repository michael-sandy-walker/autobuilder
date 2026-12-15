package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.build.PackageConsolidationService;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.PromptTokenBudget;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-MO slice 4: the built-in's evolution with the model reasoning first -- only the effort of its call differs. */
class ReasoningEvolutionTest {

    private final LLMClient client = mock(LLMClient.class);
    private final LLMAgentProtocolInvoker invoker = mock(LLMAgentProtocolInvoker.class);
    private BuiltInEvolution builtIn;

    @BeforeEach
    void setUp() {
        var consolidation = mock(PackageConsolidationService.class);
        when(consolidation.consolidate(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(invoker.callWithValidation(any(), anyString(), anyString(), any(), any(), any(), any())).thenReturn(
                LLMResponseResult.success(new EvolutionOutcome(List.of(new FileMutation("A.java", "class A {}")), List.of(),
                        "edit", "#raw"), "#raw"));
        builtIn = new BuiltInEvolution(client, invoker, consolidation, new PromptTokenBudget());
    }

    private static ReasoningEvolution at(BuiltInEvolution builtIn, String effort) {
        var config = new CapabilityExecutionProperties();
        config.getReasoningEvolution().setEffort(effort);
        return new ReasoningEvolution(builtIn, config);
    }

    private static CandidateCapability.Request request() {
        return new CandidateCapability.Request("goal", List.of(), Map.of("A.java", "class A"), java.util.Set.of(), false,
                List.of(new CandidateCapability.Section("Task", "change A")), "cycle-1", null, false);
    }

    private ModelPort modelAsked() {
        var model = ArgumentCaptor.forClass(ModelPort.class);
        verify(invoker).callWithValidation(model.capture(), anyString(), anyString(), any(), any(), any(), any());
        return model.getValue();
    }

    @Test
    void itAsksTheSameCallAtItsEffort_andAnswersWhatTheBuiltInWould() {
        var answer = ((CapabilityResult.Success<CandidateCapability.Answer>) at(builtIn, "medium").execute(request(), null)).output();

        assertThat(answer).isInstanceOf(CandidateCapability.Changes.class);
        var conversation = List.of(new Message("user", "change A"));
        modelAsked().ask(conversation);
        verify(client).ask(conversation, "medium");
    }

    @Test
    void theBuiltInItselfKeepsTheConfiguredEffort() {
        builtIn.execute(request(), null);

        assertThat(modelAsked()).isSameAs(client);
    }

    @Test
    void itIsAVersionOfItsOwn_thatChangesWithTheEffort() {
        var medium = at(builtIn, "medium").descriptor();
        assertThat(medium.reference().id()).isEqualTo(ReasoningEvolution.ID);
        assertThat(medium.reference().version()).isNotEqualTo(builtIn.descriptor().reference().version());
        assertThat(at(builtIn, "high").descriptor().reference().version()).as("another effort, another version")
                .isNotEqualTo(medium.reference().version());
        assertThat(medium.provides()).isEqualTo(builtIn.descriptor().provides());
        assertThat(medium.contracts()).isEqualTo(builtIn.descriptor().contracts());
        assertThat(medium.permissions()).isEqualTo(builtIn.descriptor().permissions());
    }
}
