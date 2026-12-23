package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autobuilder's own reading of whether work items are the same work: within one plan all the others in one prompt, for
 * two projects one pair at a time. A model, because the string metric failed at it (2026-06-04: 6 of 7 real duplicates
 * scored below its threshold, a distinct pair above it).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInGoalEquivalence implements GoalEquivalenceCapability {

    /** The confidence the model has to give for its match to be one; the number goes no further. */
    static final double CONFIDENCE_THRESHOLD = 0.7;

    private static final Pattern MATCH_LINE = Pattern.compile("(?im)^\\s*Match:\\s*(NONE|\\d+)\\s*$");
    private static final Pattern CONFIDENCE_LINE = Pattern.compile("(?im)^\\s*Confidence:\\s*([0-9]*\\.?[0-9]+)\\s*$");

    private static final String SYSTEM_PROMPT = """
            You assess whether two software work-item descriptions name the same piece of work or logically belong together.
            Base the answer on what code the work would touch and what behaviour it delivers, not on surface wording.
            Answer strictly in the requested format with no extra commentary.
            """;

    private static final String GOAL_SYSTEM = "You compare the goals of two software projects that are being merged into one."
            + " Answer only in the format asked for.";

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "goal-equivalence"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInGoalEquivalence.class))), "Autobuilder's comparison of goals",
                Set.of(new CapabilityType("autobuilder", "goal-equivalence", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        return new CapabilityResult.Success<>(request.purpose() == null ? withinOnePlan(request) : betweenProjects(request),
                List.of(), Map.of());
    }

    private Answer withinOnePlan(Request request) {
        String prompt = request.relation() == Relation.SAME_WORK ? samePrompt(request.item(), request.others())
                : belongsPrompt(request.item(), request.others());
        try {
            ResponseEntity<ChatResponse> response;
            try (var llmPurpose = LlmCallContext.scopeIfUnscoped("goal-adoption")) {
                response = llmClient.ask(List.of(new Message("system", SYSTEM_PROMPT), new Message("user", prompt)));
            }
            String reply = response.getBody() == null ? null : response.getBody().getFirstContent();
            return reply == null || reply.isBlank() ? new Unusable("no answer came back", null) : read(reply, request.others());
        } catch (Exception e) {
            log.warn("T4-AJ: reviewer LLM call failed ({}) — no match", e.getMessage());
            return new Unusable(String.valueOf(e.getMessage()), null);
        }
    }

    /** T4-EG: one from each project, asked pair by pair; the first that is the same work is the match. */
    private Answer betweenProjects(Request request) {
        String theirs = withCriteria(request.item());
        for (Item ours : request.others()) {
            String reply;
            try (var llmPurpose = LlmCallContext.scopeIfUnscoped("project-input")) {
                var response = llmClient.ask(List.of(new Message("system", GOAL_SYSTEM), new Message("user",
                        "BOTH PROJECTS ARE FOR:\n" + request.purpose()
                                + "\n\nA GOAL OF THE RECEIVING PROJECT:\n" + withCriteria(ours)
                                + "\n\nA GOAL OF THE PROJECT BROUGHT INTO IT:\n" + theirs
                                + "\n\nAre these the same piece of work -- would finishing one finish the other? SAME only when they ask"
                                + " for the same thing; a goal that is a part of the other, or covers more, is DIFFERENT.\n\nANSWER: SAME or DIFFERENT")), null);
                reply = response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
            } catch (Exception e) {
                log.warn("T4-EC: a comparison call failed ({}) -- it answers nothing", e.getMessage());
                return new Unusable(String.valueOf(e.getMessage()), null);
            }
            if (reply != null && reply.contains("SAME") && !reply.contains("DIFFERENT")) return new Match(ours.id(), "");
        }
        return new NoMatch("");
    }

    private static String withCriteria(Item item) {
        StringBuilder out = new StringBuilder(item.text());
        for (String c : item.criteria()) out.append("\n  - ").append(c);
        return out.toString();
    }

    private static String belongsPrompt(Item orphan, List<Item> others) {
        StringBuilder sb = new StringBuilder();
        sb.append("ORPHANED WORK ITEM (its parent was retired; it carries merged work):\n");
        sb.append(orphan.text()).append("\n\n");
        sb.append("CANDIDATE WORK ITEMS (active elsewhere in the plan):\n");
        for (int i = 0; i < others.size(); i++) {
            sb.append(i + 1).append(". ").append(others.get(i).text()).append("\n");
        }
        sb.append("""

                Which candidate (if any) does the orphan logically belong with — the same piece of work, or a direct sub-task of it?
                Respond with exactly two lines:
                Match: <candidate number, or NONE>
                Confidence: <0.0-1.0>
                """);
        return sb.toString();
    }

    private static String samePrompt(Item subject, List<Item> others) {
        // First field run (2026-06-11 02:08) produced description-only false positives at 0.85-0.95
        // confidence on same-file-different-rule pairs ("bookId 404" folded into "memberId 404").
        // Acceptance criteria separate such pairs crisply, so they go into the prompt.
        StringBuilder sb = new StringBuilder();
        sb.append("WORK ITEM UNDER REVIEW:\n");
        sb.append(subject.text()).append("\n");
        appendCriteria(sb, subject);
        sb.append("\nOTHER WORK ITEMS IN THE SAME PLAN:\n");
        for (int i = 0; i < others.size(); i++) {
            sb.append(i + 1).append(". ").append(others.get(i).text()).append("\n");
            appendCriteria(sb, others.get(i));
        }
        sb.append("""

                Which other item (if any) names the SAME piece of work, such that completing one makes the other redundant?
                Items whose acceptance criteria check different rules, different fields, or different endpoints are NOT the same work.
                A sub-task, prerequisite, or component of an item is NOT the same work — answer NONE for those.
                Respond with exactly two lines:
                Match: <item number, or NONE>
                Confidence: <0.0-1.0>
                """);
        return sb.toString();
    }

    /** Every criterion, uncut: each, and every part of one, can be what tells two near-identical goals apart. */
    private static void appendCriteria(StringBuilder sb, Item item) {
        for (String criterion : item.criteria()) {
            if (!criterion.isBlank()) sb.append("   - ").append(criterion).append("\n");
        }
    }

    /** The {@code Match:} and {@code Confidence:} lines. */
    private static Answer read(String reply, List<Item> others) {
        Matcher match = MATCH_LINE.matcher(reply);
        Matcher conf = CONFIDENCE_LINE.matcher(reply);
        if (!match.find() || !conf.find()) {
            log.warn("T4-AJ: malformed reviewer response — no match. Raw: {}", reply.length() > 200 ? reply.substring(0, 200) : reply);
            return new Unusable("the reply names no match", reply);
        }
        String picked = match.group(1).toUpperCase(Locale.ROOT);
        if ("NONE".equals(picked)) return new NoMatch("");
        double confidence = Double.parseDouble(conf.group(1));
        if (confidence < CONFIDENCE_THRESHOLD) {
            log.info("T4-AJ: reviewer matched candidate {} but confidence {} < {} — not acting", picked, confidence, CONFIDENCE_THRESHOLD);
            return new NoMatch("");
        }
        int index = Integer.parseInt(picked) - 1;
        if (index < 0 || index >= others.size()) return new Unusable("the reply names an item that is not there", reply);
        log.info("T4-AJ: reviewer matched candidate {} (confidence {})", others.get(index).id(), confidence);
        return new Match(others.get(index).id(), "");
    }
}
