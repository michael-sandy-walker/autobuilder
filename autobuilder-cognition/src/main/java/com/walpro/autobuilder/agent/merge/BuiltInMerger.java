package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.port.ResponseParser;

import com.walpro.autobuilder.port.ModelPort;

import com.walpro.autobuilder.run.merge.MergeOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.MergeCapability;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.util.ClassDigest;
import com.walpro.autobuilder.protocol.merge.MergeProtocolContract;
import com.walpro.autobuilder.protocol.merge.MergeResponseParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Autobuilder's own merger: the merge model, asked with the request's evidence sections. It reads nothing of the
 * cycle and writes nothing; what it answers is a {@link MergeCapability.Answer}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInMerger implements MergeCapability {

    private final ModelPort llmClient;
    private final ResponseParser<MergeOutcome> parser = new MergeResponseParser();

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "merge"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInMerger.class))), "Autobuilder's merge model",
                Set.of(new CapabilityType("autobuilder", "merge", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        log.info("Submitting merge request to LLM for {}", request.path());
        List<Message> conversation = List.of(
                new Message("system", MergeProtocolContract.getSystemPrompt()),
                new Message("user", MergeHost.prompt(request.evidence())));
        ResponseEntity<ChatResponse> response;
        try (var llmPurpose = com.walpro.autobuilder.client.LlmCallContext.scopeIfUnscoped("merge")) {
            response = llmClient.ask(conversation);
        }
        ChatResponse body = response.getBody();
        if (body == null || body.getFirstContent() == null) {
            return success(new Unusable("Empty or null LLM response", null));
        }
        String content = body.getFirstContent();
        if (!MergeProtocolContract.isValidResponse(content)) {
            return success(new Unusable("Invalid merge response format", content));
        }
        MergeOutcome parsed = parser.parse(content);
        return success(parsed.successful()
                ? new Merged(parsed.mergedContent(), parsed.reasoning(), content)
                : new Unusable(parsed.reasoning(), content));
    }

    private static CapabilityResult<Answer> success(Answer answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }
}
