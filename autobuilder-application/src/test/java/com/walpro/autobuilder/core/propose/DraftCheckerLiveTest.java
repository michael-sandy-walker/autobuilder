package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.investigate.LogInvestigator;
/**
 * T4-FA: the draft corpus through {@link DraftChecker} at run settings (local model, temperature 0, reasoning none,
 * one sample per draft). Off unless {@code -Dt4fa.check=<corpus.json>} (written by
 * {@code scripts/t4ez_draft_tickets.py --prepare-t4fa}). Asserts nothing: every outcome, citation, objection and probe
 * goes to {@code <corpus>.results.json} for scoring against the rule on the ticket. A source that no longer exists on
 * disk is left out and named in the record. With {@code -Dt4fa.record=<project dir>} (and {@code -Dt4fa.run=<the run archive's stamp>})
 * each outcome is also recorded in that project's decision record (T4-FB).
 */
@EnabledIfSystemProperty(named = "t4fa.check", matches = ".+")
class DraftCheckerLiveTest {

    /** A draft's title when it is a JSON object with one, else its first line. */
    private static String title(ObjectMapper mapper, String draft) {
        try {
            JsonNode d = mapper.readTree(draft);
            if (d.hasNonNull("title")) return d.get("title").asText();
        } catch (Exception ignored) {
            // not JSON
        }
        return draft.strip().lines().findFirst().orElse("");
    }

    @Test
    void checksEachDraftOfTheCorpus() throws Exception {
        LLMClient llm = new LLMClient(new LlmCircuitBreaker());
        ReflectionTestUtils.setField(llm, "apiUrl", System.getProperty("t4ez.url", "http://localhost:11434/v1/chat/completions"));
        ReflectionTestUtils.setField(llm, "apiKey", "local");
        ReflectionTestUtils.setField(llm, "model", System.getProperty("t4ez.model", "qwen3.8"));
        ReflectionTestUtils.setField(llm, "readTimeoutMs", 300_000);
        ReflectionTestUtils.setField(llm, "reasoningEffort", System.getProperty("t4ez.effort", "none"));
        ReflectionTestUtils.setField(llm, "readTimeoutEscalationFactor", 1.0);
        ReflectionTestUtils.setField(llm, "retryMaxAttempts", 1);
        ReflectionTestUtils.setField(llm, "responseReserveTokens", 4096);
        ReflectionTestUtils.setField(llm, "contextWindowTokens", 32768);
        Method init = LLMClient.class.getDeclaredMethod("init");
        init.setAccessible(true);
        init.invoke(llm);

        Path corpusPath = Path.of(System.getProperty("t4fa.check"));
        String only = System.getProperty("t4fa.only", "");
        ObjectMapper mapper = new ObjectMapper();
        JsonNode corpus = mapper.readTree(corpusPath.toFile());
        ArrayNode out = mapper.createArrayNode();
        DraftChecker checker = new DraftChecker(LogInvestigator.over(llm));
        Path resultPath = corpusPath.resolveSibling(corpusPath.getFileName() + ".results.json");
        for (JsonNode q : corpus) {
            String id = q.get("id").asText();
            if (!only.isEmpty() && !List.of(only.split(",")).contains(id)) continue;
            ObjectNode rec = out.addObject();
            rec.put("id", id);
            ArrayNode missing = rec.putArray("missing");
            Map<String, List<String>> sources = new LinkedHashMap<>();
            for (Iterator<Map.Entry<String, JsonNode>> it = q.get("logs").fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                Path p = Path.of(e.getValue().asText());
                if (Files.isRegularFile(p)) sources.put(e.getKey(), Files.readAllLines(p, StandardCharsets.UTF_8));
                else missing.add(e.getKey());
            }
            Path tree = Path.of(q.get("tree").asText());
            if (!Files.isDirectory(tree)) {
                missing.add("tree");
                tree = null;
            }
            String yardstick = q.hasNonNull("yardstick") ? q.get("yardstick").asText() : null;
            long t0 = System.currentTimeMillis();
            DraftChecker.Sources in = new DraftChecker.Sources(sources, tree, q.get("decisions").asText(), yardstick);
            String record = System.getProperty("t4fa.record", "");
            DraftChecker.Result v = record.isEmpty() ? checker.check(q.get("draft").asText(), in, null)
                    : checker.checkAndRecord(title(mapper, q.get("draft").asText()), List.of(), q.get("draft").asText(), null, in, null,
                    new com.walpro.autobuilder.core.decisions.DecisionRecord(Path.of(record)),
                    new com.walpro.autobuilder.core.decisions.DecisionRecord.Run(Path.of(record).getFileName().toString(),
                            null, null, System.getProperty("t4fa.run"), null)).result();
            System.out.printf("T4-FA check %-8s %-9s objections=%d probes=%d  %ds%n", id, v.outcome(),
                    v.objections().size(), v.investigation().steps().size(), (System.currentTimeMillis() - t0) / 1000);
            rec.put("outcome", v.outcome().name());
            rec.put("reason", v.reason());
            rec.put("corrected", v.corrected());
            rec.put("answer", v.investigation().answer());
            ArrayNode cites = rec.putArray("restsOn");
            v.restsOn().forEach(c -> cites.addObject().put("source", c.source()).put("text", c.text())
                    .put("holds", c.holds()).put("line", c.line()));
            ArrayNode notIn = rec.putArray("notIn");
            v.notIn().forEach(c -> notIn.addObject().put("source", c.source()).put("text", c.text())
                    .put("holds", c.holds()).put("line", c.line()));
            ArrayNode obj = rec.putArray("objections");
            v.objections().forEach(obj::add);
            ArrayNode steps = rec.putArray("steps");
            v.investigation().steps().forEach(s -> steps.addObject().put("probe", s.probe()).put("result", s.result()));
            mapper.writerWithDefaultPrettyPrinter().writeValue(resultPath.toFile(), out);
        }
    }
}
