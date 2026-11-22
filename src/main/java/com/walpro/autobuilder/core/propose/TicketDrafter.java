package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.client.dto.ChatResponse;
import com.walpro.autobuilder.client.dto.Message;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-FC: after a run, the loop's own model reads Autobuilder's roadmap index and the run's digest and drafts what
 * Autobuilder's OWN code should change -- the prompt as measured (T4-EZ, 2026-11-18: it found the false completion's
 * defect once the digest carried the ticket, the yardstick result and the added requirements). No reasoning: measured,
 * reasoning makes it find less.
 */
@Slf4j
@Component
public class TicketDrafter {

    static final String PROMPT = """
            You are the development lead of Autobuilder, a system that evolves software projects with language
            models. Below is (1) Autobuilder's roadmap index -- every ticket with its ID, status and title -- and (2) the
            evidence of one run Autobuilder just finished on a target project.

            Your job: decide what Autobuilder's OWN code should change, based on this run. Find misbehaviour of Autobuilder
            itself (not of the target project's code): a check that judged wrongly, a mechanism that undid or ignored another,
            work repeated without progress, a decision recorded wrongly, requirements that should not have been in force, a
            missing capability the run needed. Quote the evidence lines that show it.

            Where the yardstick result disagrees with the loop's own conclusion (the loop closed but the yardstick failed, or the reverse), explaining that disagreement comes first.
            For each finding write a draft ticket. If an existing ticket in the index already covers it, give its ID instead
            of a new ticket. If the run shows nothing Autobuilder should change, say so -- do not invent work.

            Answer with JSON only:
            {"drafts": [{"title": "...", "observed": "... (quote evidence)", "suspected_cause": "...",
                         "tier": "T1 correctness bug | T2 policy | T4 missing capability | T5 observability",
                         "existing_ticket": "<ID or null>", "definition_of_done": "..."}],
             "nothing_to_file": false}
            At most 5 drafts.

            === ROADMAP INDEX ===
            {roadmap}

            === RUN EVIDENCE ===
            {evidence}
            """;

    /** One draft as the model wrote it; {@code json} is the whole object. */
    public record Draft(String title, String observed, String suspectedCause, String tier, String existingTicket,
                        String definitionOfDone, JsonNode json) {
    }

    /** The drafts, whether the model said there is nothing to file, and its raw answer; null drafts = no usable answer. */
    public record Drafting(List<Draft> drafts, boolean nothingToFile, String answer) {
        public boolean answered() {
            return drafts != null;
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern OBJECT = Pattern.compile("\\{.*\\}", Pattern.DOTALL);

    private final LLMClient llm;

    @Autowired
    public TicketDrafter(LLMClient llm) {
        this.llm = llm;
    }

    static String prompt(List<String> roadmap, String evidence) {
        return PROMPT.replace("{roadmap}", String.join("\n", roadmap)).replace("{evidence}", evidence);
    }

    public Drafting draft(List<String> roadmap, String evidence) {
        String answer;
        try (var scope = LlmCallContext.scope("ticket-drafter", null)) {
            ResponseEntity<ChatResponse> r = llm.ask(List.of(new Message("user", prompt(roadmap, evidence))));
            answer = r == null || r.getBody() == null ? null : r.getBody().getFirstContent();
        } catch (RuntimeException e) {
            log.info("T4-FC: the drafter did not answer -- {}", e.getMessage());
            return new Drafting(null, false, null);
        }
        return parse(answer);
    }

    static Drafting parse(String answer) {
        if (answer == null) return new Drafting(null, false, null);
        Matcher m = OBJECT.matcher(answer);
        JsonNode root;
        try {
            root = m.find() ? MAPPER.readTree(m.group()) : null;
        } catch (Exception e) {
            root = null;
        }
        if (root == null || !root.isObject()) return new Drafting(null, false, answer);
        List<Draft> drafts = new ArrayList<>();
        for (JsonNode d : root.path("drafts")) {
            if (!d.isObject()) continue;
            drafts.add(new Draft(text(d, "title"), text(d, "observed"), text(d, "suspected_cause"), text(d, "tier"),
                    text(d, "existing_ticket"), text(d, "definition_of_done"), d));
        }
        return new Drafting(drafts, root.path("nothing_to_file").asBoolean(false), answer);
    }

    private static String text(JsonNode d, String field) {
        JsonNode v = d.get(field);
        return v == null || v.isNull() ? null : v.isTextual() ? v.asText() : v.toString();
    }
}
