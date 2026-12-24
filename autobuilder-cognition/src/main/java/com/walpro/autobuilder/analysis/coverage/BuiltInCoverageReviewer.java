package com.walpro.autobuilder.analysis.coverage;

import com.walpro.autobuilder.capability.api.CoverageReviewCapability;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Autobuilder's own coverage review: one prompt with the specification and the work items that ended. */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInCoverageReviewer implements CoverageReviewCapability {

    /** Work items named in the prompt at most, the earliest first, so it stays within the window. */
    private static final int MAX_PROMPT_GOALS = 25;

    private static final String SYSTEM_PROMPT = """
            You are a software project coverage analyst.
            Your task is to identify requirements from a root goal that were never addressed by the attempted work items.
            Be concise and focus only on functionally significant gaps — do not invent new features beyond what the root goal states.
            """;

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "coverage-review"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInCoverageReviewer.class))), "Autobuilder's review of what no work item took up",
                Set.of(new CapabilityType("autobuilder", "coverage-review", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        String reply;
        try (var llmPurpose = LlmCallContext.scopeIfUnscoped("coverage-review")) {
            var response = llmClient.ask(List.of(new Message("system", SYSTEM_PROMPT), new Message("user",
                    prompt(request.specification(), request.attempted().stream().limit(MAX_PROMPT_GOALS).toList()))));
            reply = response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
        return new CapabilityResult.Success<>(reply == null ? new Unusable("no answer came back", null)
                : new Reviewed(parseResponse(reply)), List.of(), Map.of());
    }

    private static String prompt(String rootDescription, List<Attempted> terminals) {
        StringBuilder sb = new StringBuilder();
        sb.append("Root goal (the full feature set to implement):\n");
        sb.append(rootDescription).append("\n\n");
        sb.append("Work items attempted (completed or given up):\n");
        for (int i = 0; i < terminals.size(); i++) {
            String status = terminals.get(i).completed() ? "COMPLETED" : "GIVEN_UP";
            sb.append(i + 1).append(". [").append(status).append("] ").append(terminals.get(i).text()).append("\n");
        }
        sb.append("""

                Identify any significant features from the root goal that are NOT meaningfully covered by any of the attempted work items.
                Consider paraphrasing and partial coverage when assessing — do not report a feature as missing if a closely related work item addressed it.
                Do NOT propose work items that paraphrase or restate any GIVEN_UP entry above. If all significant features have already been attempted, respond with #COMPLETE.

                If all requirements from the root goal appear to be covered, respond with exactly:
                #COMPLETE

                Otherwise, list ONLY the missing requirements, one per line, prefixed with "- ":
                - <missing requirement 1>
                - <missing requirement 2>
                """);
        return sb.toString();
    }

    /**
     * Parses the LLM response into a list of missing feature strings.
     * Returns empty list if response contains {@code #COMPLETE} or no {@code "- "} lines.
     */
    static List<String> parseResponse(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String trimmed = raw.trim();

        if (trimmed.contains("#COMPLETE")) {
            log.info("LLM confirmed full coverage (#COMPLETE)");
            return List.of();
        }

        List<String> missing = new ArrayList<>();
        for (String line : trimmed.split("\n")) {
            String stripped = line.strip();
            if (stripped.startsWith("- ")) {
                String feature = stripped.substring(2).strip();
                if (!feature.isBlank()) {
                    missing.add(feature);
                }
            }
        }

        if (missing.isEmpty()) {
            log.info("LLM response contained no '- ' prefixed lines — treating as no gaps");
        } else {
            log.info("LLM identified {} missing feature(s)", missing.size());
        }

        return missing;
    }
}
