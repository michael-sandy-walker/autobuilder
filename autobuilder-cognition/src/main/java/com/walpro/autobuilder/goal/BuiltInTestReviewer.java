package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.TestReviewCapability;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Autobuilder's own reading of a test beside the claim it checks. */
@Component
@RequiredArgsConstructor
public class BuiltInTestReviewer implements TestReviewCapability {

    static final String REVIEW_SYSTEM = """
            You check whether a test checks a requirement -- as the requirement is WORDED. You see the requirement, \
            the specification it comes from, and the test. You do not see the code, and must not guess at it.
            A test passes the check when it exercises every case and every form the requirement names, with the \
            values and wordings it gives, and asserts what the requirement says the result is. It fails the check \
            when it leaves out a named case or form, uses a different example or wording than the one given, \
            asserts something weaker than the requirement, or asserts something the requirement does not say.
            Answer with the first line exactly "VERDICT: PASS" or "VERDICT: FAIL", then one short paragraph naming \
            what is missing or wrong.""";

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "test-review"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInTestReviewer.class))), "Autobuilder's reading of a test beside its claim",
                Set.of(new CapabilityType("autobuilder", "test-review", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    /** A model that cannot be reached is a failed call, not an answer: nothing may be concluded from it. */
    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        try {
            return new CapabilityResult.Success<>(verdict(ask(REVIEW_SYSTEM, "REQUIREMENT:\n" + request.claim()
                    + "\n\nSPECIFICATION:\n" + request.specification() + "\n\nTEST:\n" + request.test(), "derived-test-review")), List.of(), Map.of());
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
    }

    static Answer verdict(String answer) {
        if (answer == null) return new Unusable("the review gave no verdict", null);
        String a = answer.strip();
        int nl = a.indexOf('\n');
        String first = (nl < 0 ? a : a.substring(0, nl)).strip().toUpperCase(Locale.ROOT);
        String why = nl < 0 ? "" : a.substring(nl + 1).strip();
        if (first.contains("VERDICT: PASS")) return new Reviewed(true, why);
        if (first.contains("VERDICT: FAIL")) return new Reviewed(false, why);
        return new Unusable("the review gave no verdict", answer);
    }

    private String ask(String system, String user, String label) {
        try (var purpose = LlmCallContext.scopeIfUnscoped(label)) {
            var reply = llmClient.ask(List.of(new Message("system", system), new Message("user", user)));
            return reply == null || reply.getBody() == null ? "" : reply.getBody().getFirstContent();
        }
    }
}
