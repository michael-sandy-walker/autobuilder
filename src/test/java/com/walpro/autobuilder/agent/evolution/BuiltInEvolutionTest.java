package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.agent.shared.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.agent.shared.LLMResponseResult;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.build.PackageConsolidationService;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.client.PromptTokenBudget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.roles.evolution.EvolutionBriefing;
/** The built-in provider asked with the brief the host builds: what the model is shown, and what its answer becomes. */
@ExtendWith(MockitoExtension.class)
class BuiltInEvolutionTest {

    @Mock private LLMClient llmClient;
    @Mock private LLMAgentProtocolInvoker protocolInvoker;
    @Mock private SymbolGroundingService groundingService;
    @Mock private PackageConsolidationService packageConsolidationService;

    private EvolutionBriefing briefing;
    private BuiltInEvolution provider;

    @BeforeEach
    void setUp() {
        lenient().when(groundingService.refreshGoalAnnotations(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(packageConsolidationService.consolidate(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        briefing = new EvolutionBriefing(groundingService, new PromptTokenBudget());
        provider = new BuiltInEvolution(llmClient, protocolInvoker, packageConsolidationService, new PromptTokenBudget());
    }

    private CandidateCapability.Answer ask(CycleContextData context, boolean divergent) {
        var result = provider.execute(briefing.brief(context, divergent), null);
        return ((CapabilityResult.Success<CandidateCapability.Answer>) result).output();
    }

    private void modelAnswers(EvolutionOutcome parsed, String raw) {
        when(protocolInvoker.callWithValidation(any(), anyString(), anyString(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.success(parsed, raw));
    }

    private String promptSent() {
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(protocolInvoker).callWithValidation(any(), anyString(), prompt.capture(), any(), any(), any(), any());
        return prompt.getValue();
    }

    @Test
    void aValidAnswerIsItsChangesInTheOrderGiven() {
        modelAnswers(new EvolutionOutcome(List.of(new FileMutation("src/Main.java", "class Main {}"),
                new FileMutation("src/A.java", "class A {}")), List.of("src/Obsolete.java"), "Parsed.", "#Evolution raw"),
                "#Evolution raw");

        assertThat(ask(CycleContextData.builder().build(), false)).isEqualTo(new CandidateCapability.Changes(
                List.of(new CandidateCapability.Write("src/Main.java", "class Main {}"),
                        new CandidateCapability.Write("src/A.java", "class A {}")),
                List.of("src/Obsolete.java"), "Parsed.", "#Evolution raw"));
    }

    @Test
    void anInvalidAnswerIsUnusable_withTheReasonAndTheReply() {
        when(protocolInvoker.callWithValidation(any(), anyString(), anyString(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.failure("RAW_CONTENT", "protocol-violation"));

        assertThat(ask(CycleContextData.builder().build(), false))
                .isEqualTo(new CandidateCapability.Unusable("protocol-violation", "RAW_CONTENT"));
    }

    @Test
    void aNoDiffAnswerIsNothingToChange() {
        modelAnswers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff -- complete", "#NoDiff", false, true), "#NoDiff");

        assertThat(ask(CycleContextData.builder().build(), false))
                .isEqualTo(new CandidateCapability.NothingToChange("#NoDiff -- complete", "#NoDiff"));
    }

    @Test
    void aDivergentRequestCarriesTheDivergenceModeBlock() {
        modelAnswers(new EvolutionOutcome(List.of(new FileMutation("src/Main.java", "class Main {}")), List.of(), "d", "#d"), "#d");

        ask(CycleContextData.builder().build(), true);

        assertThat(promptSent()).contains("Divergence Mode Triggered");
    }

    @Test
    void theBriefRefreshesGoalAnnotations_andThePromptShowsTheRefreshedText() {
        var stale = new com.walpro.autobuilder.run.goal.GoalEntity();
        stale.setId("g-1");
        stale.setDescription("Create MemberService [UNDEFINED]");
        stale.setStatus(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        var fresh = new com.walpro.autobuilder.run.goal.GoalEntity();
        fresh.setId("g-1");
        fresh.setDescription("Create MemberService");
        fresh.setStatus(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        CycleContextData context = CycleContextData.builder().currentSubGoalId("g-1")
                .currentSubGoalDescription("Create MemberService [UNDEFINED]").remainingGoals(List.of(stale)).build();
        when(groundingService.refreshGoalAnnotations(eq(context))).thenReturn(context.toBuilder()
                .currentSubGoalDescription("Create MemberService").remainingGoals(List.of(fresh)).build());
        modelAnswers(new EvolutionOutcome(List.of(new FileMutation("src/Main.java", "class Main {}")), List.of(), "ok", "#r"), "#r");

        ask(context, false);

        verify(groundingService).refreshGoalAnnotations(eq(context));
        assertThat(promptSent()).doesNotContain("[UNDEFINED]");
    }

    @Test
    void packageConsolidationShapesTheChanges() {
        var parsed = new EvolutionOutcome(List.of(new FileMutation("src/main/java/com/example/demo/model/Loan.java",
                "package com.example.demo.model;\nclass Loan {}")), List.of(), "ok", "#raw");
        var consolidated = new EvolutionOutcome(List.of(new FileMutation("src/main/java/com/example/demo/Loan.java",
                "package com.example.demo;\nclass Loan {}")), List.of(), "ok", "#raw");
        modelAnswers(parsed, "#raw");
        when(packageConsolidationService.consolidate(any(), any(), any())).thenReturn(consolidated);

        assertThat(ask(CycleContextData.builder().build(), false)).isEqualTo(new CandidateCapability.Changes(
                List.of(new CandidateCapability.Write("src/main/java/com/example/demo/Loan.java",
                        "package com.example.demo;\nclass Loan {}")), List.of(), "ok", "#raw"));
    }

    /**
     * T6-T, ladder-rows 2026-10-14_18-10-40: twelve of 43 answers were the class exactly as it stood, one ten times over
     * 90 minutes. An answer that changes nothing is asked again, and told so.
     */
    @Test
    void anAnswerIdenticalToTheFileAsItStandsIsAskedAgain_andToldItChangesNothing() {
        String path = "src/main/java/zeta/Quill.java";
        String quill = "package zeta;\n\npublic class Quill {\n    int nib() { return 1; }\n}\n";
        Map<String, String> tree = Map.of(path, quill);

        String same = "```java [" + path + "]\n" + quill + "```\n";
        String changed = "```java [" + path + "]\n" + quill.replace("return 1;", "return 2;") + "```\n";

        assertThat(provider.whatItChangesNot(same, tree, false)).contains("identical to " + path, "changes nothing", "#NoDiff");
        assertThat(provider.whatItChangesNot(changed, tree, false)).isNull();
        assertThat(provider.whatItChangesNot("#NoDiff\nalready done", tree, false)).as("a declared no-op is its own case").isNull();
    }

    /** A file the brake holds, rewritten again, is asked again for edits; an edit of it goes through. */
    @Test
    void aRewriteOfAFileTheBrakeHoldsIsAskedAgainForEdits() {
        String path = "src/main/java/zeta/Quill.java";
        StringBuilder sb = new StringBuilder("package zeta;\n\npublic class Quill {\n");
        for (int i = 0; i < 20; i++) sb.append("    int nib").append(i).append("() { return ").append(i).append("; }\n");
        String quill = sb.append("}\n").toString();
        RewriteBrake brake = new RewriteBrake();
        brake.tested(Map.of(path, quill), List.of(new FileMutation(path, quill.replaceAll("return (\\d+);", "return -$1;"))), false);
        ReflectionTestUtils.setField(provider, "rewriteBrake", brake);
        Map<String, String> tree = Map.of(path, quill);

        String rewrite = "```java [" + path + "]\n" + quill.replaceAll("return (\\d+);", "return $1 * 2;") + "```\n";
        String edit = "```java [" + path + "]\n" + quill.replace("return 3;", "return 33;") + "```\n";

        assertThat(provider.whatItChangesNot(rewrite, tree, false)).contains("rewrites " + path + " again", "edit blocks");
        assertThat(provider.whatItChangesNot(edit, tree, false)).isNull();
    }

    /** T4-EE: on a retry the prompt offers one question of the run's log, and the invoker can answer it. */
    @Test
    @SuppressWarnings("unchecked")
    void aRetryOffersOneLogQuestion_aFirstAttemptDoesNot() {
        var consultation = mock(com.walpro.autobuilder.investigate.LogConsultation.class);
        when(consultation.offerBlock()).thenReturn("--- THIS RUN'S LOG --- offer");
        when(consultation.answer(eq("#LogQuestion q"), eq("evolution"), any(), any())).thenReturn("the answer");
        ReflectionTestUtils.setField(provider, "logConsultation", consultation);
        when(protocolInvoker.callWithValidation(any(), anyString(), anyString(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.failure(null, "none"));

        ask(CycleContextData.builder().rejectionFeedback(List.of("rejected: it did not compile")).build(), false);
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Function<String, String>> consult = ArgumentCaptor.forClass(Function.class);
        verify(protocolInvoker).callWithValidation(any(), anyString(), prompt.capture(), any(), any(), any(), consult.capture());
        assertThat(prompt.getValue()).contains("--- THIS RUN'S LOG --- offer");
        assertThat(consult.getValue().apply("#LogQuestion q")).isEqualTo("the answer");

        clearInvocations(protocolInvoker);
        ask(CycleContextData.builder().build(), false);
        verify(protocolInvoker).callWithValidation(any(), anyString(), prompt.capture(), any(), any(), any(), consult.capture());
        assertThat(prompt.getValue()).doesNotContain("THIS RUN'S LOG");
        assertThat(consult.getValue()).isNull();
    }

    /** T4-ER: what a kept source answered earlier is in the prompt of work that has no offer of its own. */
    @Test
    void whatAKeptSourceAnsweredIsInThePrompt_withoutAnOffer() {
        var reference = mock(com.walpro.autobuilder.core.merge.ReferenceConsultation.class);
        when(reference.answersBlock(anyInt())).thenReturn("--- WHAT THE REFERENCE PROJECT x ANSWERED EARLIER --- a");
        ReflectionTestUtils.setField(provider, "referenceConsultation", reference);
        when(protocolInvoker.callWithValidation(any(), anyString(), anyString(), any(), any(), any(), any()))
                .thenReturn(LLMResponseResult.failure(null, "none"));

        ask(CycleContextData.builder().build(), false);

        assertThat(promptSent()).contains("--- WHAT THE REFERENCE PROJECT x ANSWERED EARLIER --- a")
                .doesNotContain("#ReferenceQuestion");
    }
}
