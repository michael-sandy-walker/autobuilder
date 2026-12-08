package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.agent.shared.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.agent.shared.LLMResponseResult;
import com.walpro.autobuilder.capability.api.EvaluationCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.protocol.evaluation.EvaluationProtocolContract;
import com.walpro.autobuilder.protocol.evaluation.EvaluationResponseParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Autobuilder's own evaluator: the evaluation model, asked with the request's evidence sections. It reads nothing of
 * the cycle and decides nothing about acceptance; what it answers is an {@link EvaluationCapability.Answer}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInEvaluator implements EvaluationCapability {

    private final LLMClient llmClient;
    private final LLMAgentProtocolInvoker protocolInvoker;

    private final EvaluationResponseParser parser = new EvaluationResponseParser();

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "evaluation"),
                new CapabilityVersion("1")), "Autobuilder's evaluation model",
                Set.of(new CapabilityType("autobuilder", "evaluation", 1)), Set.of(), Set.of(CONTRACT), Set.of());
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        LLMResponseResult<EvaluationOutcome> result = protocolInvoker.callWithValidation(
                llmClient,
                EvaluationProtocolContract.getSystemPrompt(),
                EvaluationHost.prompt(request.evidence()),
                EvaluationProtocolContract::isValidResponse,
                parser::parse);
        if (!result.success()) {
            log.warn("EvaluationAgent received invalid LLM response. Reason: {}. Content:\n{}",
                    result.failureReason(), result.rawContent() != null ? result.rawContent() : "[null]");
            return success(new Unusable(result.failureReason(), result.rawContent()));
        }
        EvaluationOutcome outcome = result.outcome();
        return success(new Assessment(outcome.score(),
                outcome.mutationState() == null ? null : Acceptance.valueOf(outcome.mutationState().name()),
                outcome.goalProgress() == null ? null : Progress.valueOf(outcome.goalProgress().name()),
                outcome.feedbackMessage(), outcome.recommendation(),
                parser.parseCriteriaAssessments(result.rawContent()), result.rawContent()));
    }

    private static CapabilityResult<Answer> success(Answer answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }
}
