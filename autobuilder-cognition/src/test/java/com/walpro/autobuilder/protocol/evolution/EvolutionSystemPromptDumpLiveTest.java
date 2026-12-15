package com.walpro.autobuilder.protocol.evolution;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;

/** Replay support, off unless asked: writes the evolution call's system prompt to {@code -Dprompt.out=<file>}. */
@EnabledIfSystemProperty(named = "prompt.out", matches = ".+")
class EvolutionSystemPromptDumpLiveTest {
    @Test
    void writesIt() throws Exception {
        Files.writeString(Path.of(System.getProperty("prompt.out")), EvolutionProtocolContract.getSystemPrompt());
    }
}
