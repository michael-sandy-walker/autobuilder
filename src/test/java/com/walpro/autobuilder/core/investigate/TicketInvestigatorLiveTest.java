package com.walpro.autobuilder.core.investigate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.propose.ProposeStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T4-FE instrument, off unless asked: investigates recorded drafts at run settings (local model, temperature 0,
 * reasoning none, one sample each) and writes the findings to {@code <out>}. {@code -Dt4fe.record=<decisions.ndjson>
 * -Dt4fe.drafts=<id,id> -Dt4fe.run=<dir with autobuilder.log, behaviour.ndjson, propose-digest.txt>
 * -Dt4fe.src=<source tree> -Dt4fe.roadmap=<roadmap.md> -Dt4fe.memory=<MEMORY.md> -Dt4fe.out=<file>}. Asserts nothing.
 */
@EnabledIfSystemProperty(named = "t4fe.record", matches = ".+")
class TicketInvestigatorLiveTest {

    @Test
    void investigatesTheRecordedDrafts() throws Exception {
        LLMClient llm = new LLMClient(new LlmCircuitBreaker());
        ReflectionTestUtils.setField(llm, "apiUrl", "http://localhost:11434/v1/chat/completions");
        ReflectionTestUtils.setField(llm, "apiKey", "local");
        ReflectionTestUtils.setField(llm, "model", System.getProperty("t4ez.model", "qwen3.8"));
        ReflectionTestUtils.setField(llm, "readTimeoutMs", 600_000);
        ReflectionTestUtils.setField(llm, "reasoningEffort", "none");
        ReflectionTestUtils.setField(llm, "readTimeoutEscalationFactor", 1.0);
        ReflectionTestUtils.setField(llm, "retryMaxAttempts", 1);
        ReflectionTestUtils.setField(llm, "responseReserveTokens", 4096);
        ReflectionTestUtils.setField(llm, "contextWindowTokens", 32768);
        Method init = LLMClient.class.getDeclaredMethod("init");
        init.setAccessible(true);
        init.invoke(llm);

        Path recordFile = Path.of(System.getProperty("t4fe.record"));
        List<String> ids = List.of(System.getProperty("t4fe.drafts").split(","));
        Path run = Path.of(System.getProperty("t4fe.run"));
        Map<String, List<String>> sources = new LinkedHashMap<>();
        sources.put("behaviour.ndjson", Files.readAllLines(run.resolve("behaviour.ndjson")));
        sources.put("autobuilder.log", Files.readAllLines(run.resolve("autobuilder.log")));
        sources.put("digest.txt", Files.readAllLines(run.resolve("propose-digest.txt")));
        List<String> files = TicketInvestigator.fileList(run.resolve("artifact"));
        if (!files.isEmpty()) sources.put("project-files.txt", files);
        TicketInvestigator.Sources in = new TicketInvestigator.Sources(sources, Path.of(System.getProperty("t4fe.src")),
                Path.of(System.getProperty("t4fe.roadmap")), Path.of(System.getProperty("t4fe.memory")));
        // the record file sits in a project's meta/; DecisionRecord reads it from the project directory
        DecisionRecord record = new DecisionRecord(recordFile.getParent().getParent());
        TicketInvestigator investigator = new TicketInvestigator(new LogInvestigator(llm));
        List<Map<String, Object>> out = new ArrayList<>();
        for (DecisionRecord.Entry e : record.entries()) {
            if (!ids.contains(e.id())) continue;
            long t0 = System.currentTimeMillis();
            TicketInvestigator.Findings f = investigator.investigate(ProposeStep.investigatedText(e), in);
            System.out.printf("T4-FE investigate %s -> %s %s (%d objections, %d steps, %ds)%n", e.id(), f.outcome(),
                    f.ticket() == null ? "" : f.ticket(), f.objections().size(), f.investigation().steps().size(),
                    (System.currentTimeMillis() - t0) / 1000);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("draft", e.id());
            m.put("findings", f);
            out.add(m);
            new ObjectMapper().findAndRegisterModules().enable(SerializationFeature.INDENT_OUTPUT)
                    .writeValue(Path.of(System.getProperty("t4fe.out")).toFile(), out);
        }
    }
}
