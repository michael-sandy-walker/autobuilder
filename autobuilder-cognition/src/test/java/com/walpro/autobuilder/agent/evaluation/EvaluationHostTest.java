package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.port.CapabilityRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.protocol.evaluation.EvaluationResponseParser;

@ExtendWith(MockitoExtension.class)
/** T4-ME evaluation role: the host briefs an evaluator it can swap, and reads its typed answer back. */
class EvaluationHostTest {

    @Mock private LLMClient llmClient;
    @Mock private LLMAgentProtocolInvoker protocolInvoker;

    private EvaluationHost adapter;

    @BeforeEach
    void setup() {
        adapter = new EvaluationHost(new BuiltInEvaluator(llmClient, protocolInvoker), CapabilityRunner.unrecorded());
    }

    @Test
    void evaluateRaw_acceptsValidMutation() {
        String validResponse = """
            #Evaluation
            Score: 0.91
            MutationAcceptanceState: ACCEPTED
            GoalProgressState: PROGRESSING
            Message: Looks good.
            """;

        EvaluationOutcome parsed = new EvaluationResponseParser().parse(validResponse);

        when(protocolInvoker.callWithValidation(
                any(),
                anyString(),
                anyString(),
                any(),
                any()
        )).thenReturn(LLMResponseResult.success(parsed, validResponse));

        CycleContextData context = CycleContextData.builder()
                .score(0.80)
                .projectDiff(new ProjectDiffResult(null, Map.of("src/Main.java", "changed"), Set.of()))
                .currentGoalDescription("Improve logic")
                .build();

        ParsedEvaluation actual = adapter.evaluate(context);

        assertThat(actual.outcome().score()).isEqualTo(0.91);
        assertThat(actual.outcome().mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(actual.outcome().goalProgress()).isEqualTo(GoalProgressState.PROGRESSING);
        assertThat(actual.outcome().feedbackMessage()).contains("Looks good.");
    }

    @Test
    void evaluate_withCriteriaCheckBlock_parsesAssessments() {
        String responseWithCriteria = """
                #Evaluation
                Score: 0.54
                MutationAcceptanceState: ACCEPTED
                GoalProgressState: STAGNATING
                CriteriaCheck:
                [1] \u2713 POST /books returns HTTP 201 with book body
                [2] \u2717 GET /books returns all previously created books \u2014 endpoint not implemented yet
                Message: POST /books implemented; GET /books missing.
                """;

        EvaluationOutcome parsed = new EvaluationResponseParser().parse(responseWithCriteria);

        when(protocolInvoker.callWithValidation(
                any(), anyString(), anyString(), any(), any()
        )).thenReturn(LLMResponseResult.success(parsed, responseWithCriteria));

        CycleContextData context = CycleContextData.builder()
                .score(0.60)
                .projectDiff(new ProjectDiffResult(null, Map.of("src/BooksController.java", "changed"), Set.of()))
                .currentGoalDescription("Implement books API")
                .build();

        ParsedEvaluation result = adapter.evaluate(context);

        assertThat(result.criteriaAssessments()).hasSize(2);
        assertThat(result.criteriaAssessments().get(0)).contains("\u2713").contains("POST /books");
        assertThat(result.criteriaAssessments().get(1)).contains("\u2717").contains("GET /books");
    }

    @SuppressWarnings("unchecked")
    @Test
    void evaluateRaw_withInvalidLLMResponse_returnsFallback() {
        CycleContextData context = CycleContextData.builder()
                .score(0.9)
                .projectDiff(new ProjectDiffResult(null, Map.of("X.java", "changed"), Set.of()))
                .currentGoalDescription("Test fallback")
                .build();

        when(protocolInvoker.callWithValidation(
                any(),
                anyString(),
                anyString(),
                any(Predicate.class),
                any(Function.class)
        )).thenReturn(LLMResponseResult.failure("invalid", "raw"));

        ParsedEvaluation parsed = adapter.evaluate(context);

        assertThat(parsed.outcome().score()).isNull();
        assertThat(parsed.outcome().mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(parsed.outcome().goalProgress()).isEqualTo(GoalProgressState.NOT_EVALUATED);
        assertThat(parsed.outcome().feedbackMessage().toLowerCase())
                .contains("did not follow")
                .contains("protocol");
    }

    /** An evaluator a test writes: it answers with what it is given and keeps the requests it was asked. */
    private static final class ScriptedEvaluator implements com.walpro.autobuilder.capability.api.EvaluationCapability {
        final java.util.List<Request> asked = new java.util.ArrayList<>();
        final Answer answer;
        final Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts;

        ScriptedEvaluator(Answer answer, Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts) {
            this.answer = answer;
            this.contracts = contracts;
        }

        @Override
        public com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor descriptor() {
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor(
                    new com.walpro.autobuilder.kernel.domain.capability.CapabilityReference(
                            new com.walpro.autobuilder.kernel.domain.capability.CapabilityId("test", "evaluator"),
                            new com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion("1")),
                    "scripted evaluator", Set.of(), Set.of(), contracts, Set.of());
        }

        @Override
        public com.walpro.autobuilder.kernel.domain.capability.CapabilityResult<Answer> execute(
                Request request, com.walpro.autobuilder.capability.api.ExecutionContext context) {
            asked.add(request);
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityResult.Success<>(answer, java.util.List.of(), Map.of());
        }
    }

    @Test
    void aSwappedEvaluatorIsAskedWithTheCyclesPromptAndItsAssessmentIsWeighed() {
        var assessment = new com.walpro.autobuilder.capability.api.EvaluationCapability.Assessment(0.7,
                com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.ACCEPTED,
                com.walpro.autobuilder.capability.api.EvaluationCapability.Progress.FULFILLED,
                "done", "next", java.util.List.of("[1] \u2713 a"), "raw");
        var evaluator = new ScriptedEvaluator(assessment,
                Set.of(com.walpro.autobuilder.capability.api.EvaluationCapability.CONTRACT));
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-3")
                .projectDiff(new ProjectDiffResult(null, Map.of("X.java", "changed"), Set.of()))
                .currentGoalDescription("root")
                .currentSubGoalDescription("Add X")
                .currentSubGoalCriteria(java.util.List.of("a"))
                .build();

        ParsedEvaluation parsed = new EvaluationHost(evaluator, CapabilityRunner.unrecorded()).evaluate(context);

        var request = evaluator.asked.get(0);
        assertThat(request.goal()).isEqualTo("Add X");
        assertThat(request.criteria()).containsExactly("a");
        assertThat(request.cycle()).isEqualTo("cycle-3");
        assertThat(EvaluationHost.prompt(request.evidence()))
                .isEqualTo(com.walpro.autobuilder.protocol.evaluation.EvaluationProtocolContract.getUserPrompt(context, 0));
        assertThat(parsed.outcome()).isEqualTo(new EvaluationOutcome(0.7, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.FULFILLED, "done", "next"));
        assertThat(parsed.criteriaAssessments()).containsExactly("[1] \u2713 a");
    }

    @Test
    void anEvaluatorThatDoesNotAnswerTheEvaluationContractIsRefused() {
        var other = new ScriptedEvaluator(null,
                Set.of(com.walpro.autobuilder.capability.api.PlanningCapability.CONTRACT));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new EvaluationHost(other, CapabilityRunner.unrecorded()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not answer the evaluation contract");
    }

    @Test
    void anEvaluatorCannotChangeWhatItWasAskedOrWhatItAnswered() {
        var criteria = new java.util.ArrayList<>(java.util.List.of("a"));
        var request = new com.walpro.autobuilder.capability.api.EvaluationCapability.Request("g", criteria,
                java.util.List.of(), "c");
        criteria.add("b");
        assertThat(request.criteria()).containsExactly("a");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> request.criteria().add("c"))
                .isInstanceOf(UnsupportedOperationException.class);
        var checks = new java.util.ArrayList<>(java.util.List.of("[1] x"));
        var assessment = new com.walpro.autobuilder.capability.api.EvaluationCapability.Assessment(null, null, null,
                null, null, checks, null);
        checks.add("[2] y");
        assertThat(assessment.criteriaChecks()).containsExactly("[1] x");
    }
}
