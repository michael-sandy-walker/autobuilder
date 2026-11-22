package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.investigate.LogInvestigator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * T4-FC instruments, off unless asked. {@code -Dt4fc.prompt=<project> -Dt4fc.roadmap=<file>} writes the drafter's
 * prompt for that project to {@code <project>/meta/propose/prompt.txt} without a model call (port fidelity against the
 * script's saved prompts). {@code -Dt4fc.propose=<project> -Dt4fc.roadmap=<file>} runs the whole step at run settings
 * (local model, temperature 0, reasoning none). Asserts nothing; what it wrote is read by hand.
 */
class ProposeStepLiveTest {

    @Test
    @EnabledIfSystemProperty(named = "t4fc.prompt", matches = ".+")
    void writesTheDraftersPrompt() throws Exception {
        Path project = Path.of(System.getProperty("t4fc.prompt"));
        String prompt = TicketDrafter.prompt(RoadmapIndex.of(Path.of(System.getProperty("t4fc.roadmap"))), RunDigest.of(project));
        Files.createDirectories(project.resolve(ProposeStep.DIR));
        Files.writeString(project.resolve(ProposeStep.DIR).resolve("prompt.txt"), prompt);
    }

    @Test
    @EnabledIfSystemProperty(named = "t4fc.propose", matches = ".+")
    void runsTheStep() throws Exception {
        LLMClient llm = new LLMClient(new LlmCircuitBreaker());
        ReflectionTestUtils.setField(llm, "apiUrl", System.getProperty("t4ez.url", "http://localhost:11434/v1/chat/completions"));
        ReflectionTestUtils.setField(llm, "apiKey", "local");
        ReflectionTestUtils.setField(llm, "model", System.getProperty("t4ez.model", "qwen3.8"));
        ReflectionTestUtils.setField(llm, "readTimeoutMs", 1_800_000);
        ReflectionTestUtils.setField(llm, "reasoningEffort", System.getProperty("t4ez.effort", "none"));
        ReflectionTestUtils.setField(llm, "readTimeoutEscalationFactor", 1.0);
        ReflectionTestUtils.setField(llm, "retryMaxAttempts", 1);
        ReflectionTestUtils.setField(llm, "responseReserveTokens", 4096);
        ReflectionTestUtils.setField(llm, "contextWindowTokens", 32768);
        Method init = LLMClient.class.getDeclaredMethod("init");
        init.setAccessible(true);
        init.invoke(llm);
        ProposeStep step = new ProposeStep(new TicketDrafter(llm), new DraftChecker(new LogInvestigator(llm)),
                new com.walpro.autobuilder.core.investigate.TicketInvestigator(new LogInvestigator(llm)));
        ReflectionTestUtils.setField(step, "roadmap", System.getProperty("t4fc.roadmap"));
        System.out.println("T4-FC outcome: " + step.propose(Path.of(System.getProperty("t4fc.propose"))));
    }
}
