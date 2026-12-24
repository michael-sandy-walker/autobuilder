package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Autobuilder's own reading of criteria beside the specification: all of them in one prompt, a tick or a cross each. */
@Component
@RequiredArgsConstructor
public class BuiltInCriteriaGrounder implements CriteriaGroundingCapability {

    private static final Pattern ANSWER_LINE = Pattern.compile("(?m)^\\s*(\\d+)\\.\\s*([✓✗])");

    private static final String SYSTEM_PROMPT = """
            You check whether requirements are grounded in a project specification.

            A requirement is GROUNDED (✓) when the specification states it or directly implies it.
            A technical restatement of specified behaviour is grounded — e.g. a specified
            "GET /items/{id} returns 404 when absent" grounds "the item lookup distinguishes
            missing entities".

            A requirement is NOT grounded (✗) when the specification neither states nor implies
            it. Typical examples: internal type or naming choices the specification never mentions,
            constraints carried over from a past build error, exact response wording the
            specification does not demand, tests or tooling the specification never asks for.

            Judge each requirement independently, only against the specification text. Answer
            strictly in the requested format with no extra commentary.
            """;

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "criteria-grounding"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInCriteriaGrounder.class))),
                "Autobuilder's reading of criteria beside the specification",
                Set.of(new CapabilityType("autobuilder", "criteria-grounding", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        String reply;
        try (var llmPurpose = LlmCallContext.scopeIfUnscoped("criteria-grounding")) {
            var response = llmClient.ask(List.of(new Message("system", SYSTEM_PROMPT),
                    new Message("user", buildPrompt(request.specification(), request.criteria()))));
            reply = response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
        return new CapabilityResult.Success<>(read(reply, request.criteria().size()), List.of(), Map.of());
    }

    private static String buildPrompt(String specification, List<String> criteria) {
        StringBuilder sb = new StringBuilder();
        sb.append("SPECIFICATION:\n").append(specification.strip()).append("\n\nREQUIREMENTS:\n");
        for (int i = 0; i < criteria.size(); i++) {
            sb.append(i + 1).append(". ").append(criteria.get(i)).append("\n");
        }
        sb.append("""

                For EACH requirement, answer with exactly one line:
                <requirement number>. ✓ <requirement text>   (when the specification states or directly implies it)
                <requirement number>. ✗ <requirement text>   (when it does not)
                """);
        return sb.toString();
    }

    /** The {@code <n>. ✓/✗ …} lines; a criterion without one is not judged, a number that was not asked is ignored. */
    private static Answer read(String reply, int asked) {
        if (reply == null || reply.isBlank()) return new Unusable("no answer came back", reply);
        List<Verdict> verdicts = new ArrayList<>(Collections.nCopies(asked,
                new Verdict(Finding.NOT_JUDGED, "the reply leaves it out", "")));
        boolean any = false;
        Matcher m = ANSWER_LINE.matcher(reply);
        while (m.find()) {
            int index = Integer.parseInt(m.group(1));
            if (index < 1 || index > asked) continue;
            verdicts.set(index - 1, new Verdict("✓".equals(m.group(2)) ? Finding.STATED : Finding.ADDED, "", ""));
            any = true;
        }
        return any ? new Judged(verdicts) : new Unusable("the reply judges no criterion", reply);
    }
}
