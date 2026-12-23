package com.walpro.autobuilder.agent.interpretation;

import com.walpro.autobuilder.port.ResponseParser;

import com.walpro.autobuilder.port.ModelPort;

import com.walpro.autobuilder.run.evaluation.InterpretationOutcome;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.InterpretationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.util.ClassDigest;
import com.walpro.autobuilder.protocol.interpretation.InterpretationProtocolContract;
import com.walpro.autobuilder.protocol.interpretation.InterpretationResponseParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Autobuilder's own interpreter: the interpretation model, asked with the request's evidence sections. It reads
 * nothing of the cycle and enqueues nothing; what it answers is an {@link InterpretationCapability.Answer}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInInterpreter implements InterpretationCapability {

    private final ModelPort llmClient;
    private final LLMAgentProtocolInvoker protocolInvoker;

    private final ResponseParser<InterpretationOutcome> parser = new InterpretationResponseParser();

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "interpretation"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInInterpreter.class))), "Autobuilder's interpretation model",
                Set.of(new CapabilityType("autobuilder", "interpretation", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(LLMAgentProtocolInvoker.mostAsks(false));
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        LLMResponseResult<InterpretationOutcome> result = protocolInvoker.callWithValidation(
                llmClient,
                InterpretationProtocolContract.getSystemPrompt(),
                InterpretationHost.prompt(request.evidence()),
                InterpretationProtocolContract::isValidResponse,
                parser::parse);
        if (!result.success()) {
            log.warn("InterpretationAgent received invalid LLM response. Reason: {}. Content:\n{}",
                    result.failureReason(), result.rawContent() != null ? result.rawContent() : "[null]");
            return success(new Unusable(result.failureReason(), result.rawContent()));
        }
        InterpretationOutcome outcome = result.outcome();
        log.debug("InterpretationAgent LLM call succeeded. Status={}, requests={}", outcome.status(), outcome.proposedRequests());
        return success(new Advice(outcome.status(), outcome.summary(), outcome.directives(),
                outcome.proposedRequests() == null ? List.of() : outcome.proposedRequests().stream()
                        .map(requested -> Proposal.valueOf(requested.kind().name())).toList(),
                result.rawContent()));
    }

    private static CapabilityResult<Answer> success(Answer answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }
}
