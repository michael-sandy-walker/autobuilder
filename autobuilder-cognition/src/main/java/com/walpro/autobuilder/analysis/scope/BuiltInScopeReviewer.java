package com.walpro.autobuilder.analysis.scope;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.protocol.scope.SubgoalScopePromptBuilder;
import com.walpro.autobuilder.protocol.scope.SubgoalScopeProtocolContract;
import com.walpro.autobuilder.protocol.scope.SubgoalScopeResponseParser;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Autobuilder's own scope reviewer: one model reading of the change's paths and declarations beside the goals' texts. */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInScopeReviewer implements ScopeReviewCapability {

    private final ModelPort llmClient;
    private final LLMAgentProtocolInvoker invoker;

    private final SubgoalScopeResponseParser parser = new SubgoalScopeResponseParser();

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "scope-review"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInScopeReviewer.class))), "Autobuilder's reading of a change's scope",
                Set.of(new CapabilityType("autobuilder", "scope-review", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(LLMAgentProtocolInvoker.mostAsks(false));
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        LLMResponseResult<Answer> result;
        try (var llmPurpose = LlmCallContext.scopeIfUnscoped("scope-review")) {
            result = invoker.callWithValidation(llmClient, SubgoalScopeProtocolContract.getSystemPrompt(),
                    SubgoalScopePromptBuilder.buildUserPrompt(request), SubgoalScopeProtocolContract::isValidResponse, parser::parse);
        }
        if (!result.success()) log.warn("Scope review gave no usable answer: {}", result.failureReason());
        return new CapabilityResult.Success<>(result.success() ? result.outcome()
                : new Unusable(result.failureReason(), result.rawContent()), List.of(), Map.of());
    }
}
