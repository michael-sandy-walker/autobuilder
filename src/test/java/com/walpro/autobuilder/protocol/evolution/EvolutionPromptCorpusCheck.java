package com.walpro.autobuilder.protocol.evolution;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-ME instrument: the evolution prompt rendered from every archived cycle state under a corpus root
 * ({@code data/<target>/checkpoints/<cycle>/context.json}), one digest per state and variant. It runs only when
 * {@code -Devolution.prompt.corpus=<root>} names a corpus: with {@code -Devolution.prompt.record=<file>} it writes the
 * digests, with {@code -Devolution.prompt.baseline=<file>} it requires every digest to equal the recorded one -- the
 * prompt is byte-identical while its inputs move from the cycle state to the evolution brief.
 */
@EnabledIfSystemProperty(named = "evolution.prompt.corpus", matches = ".+")
class EvolutionPromptCorpusCheck {
    private static final JsonMapper JSON = JsonMapper.builder().findAndAddModules()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    @Test
    void promptsMatchTheRecordedDigests() throws Exception {
        var root = Path.of(System.getProperty("evolution.prompt.corpus"));
        List<Path> states;
        try (Stream<Path> walk = Files.walk(root, 4)) {
            states = walk.filter(p -> p.getFileName().toString().equals("context.json"))
                    .filter(p -> p.getParent().getParent().getFileName().toString().equals("checkpoints"))
                    .sorted().toList();
        }
        Map<String, String> digests = new TreeMap<>();
        for (Path state : states) {
            String key = root.relativize(state).toString();
            CycleContextData context;
            try {
                context = JSON.readValue(state.toFile(), CycleContextData.class);
            } catch (Exception unreadable) {
                digests.put(key, "unreadable");
                continue;
            }
            for (boolean divergent : new boolean[]{false, true}) {
                for (boolean treeTestsRan : new boolean[]{false, true}) {
                    String prompt = EvolutionProtocolContract.getUserPrompt(context, context.evaluationInterpretation(),
                            divergent, com.walpro.autobuilder.protocol.PromptTokenBudget.DEFAULT_PROMPT_HEADROOM_TOKENS,
                            path -> path.endsWith("pom.xml"), treeTestsRan, Map.of(), path -> false);
                    String variant = key + " divergent=" + divergent + " treeTestsRan=" + treeTestsRan;
                    digests.put(variant, HashingUtils.hashSha256(prompt));
                    var dump = System.getProperty("evolution.prompt.dump");
                    if (dump != null) {
                        var file = Path.of(dump).resolve(variant.replaceAll("[^A-Za-z0-9=.-]", "_") + ".txt");
                        Files.createDirectories(file.getParent());
                        Files.writeString(file, prompt);
                    }
                }
            }
        }
        assertThat(states).isNotEmpty();
        var record = System.getProperty("evolution.prompt.record");
        if (record != null) {
            Files.write(Path.of(record), digests.entrySet().stream().map(e -> e.getKey() + "\t" + e.getValue()).toList());
        }
        var baseline = System.getProperty("evolution.prompt.baseline");
        if (baseline != null) {
            Map<String, String> expected = new TreeMap<>();
            for (String line : Files.readAllLines(Path.of(baseline))) {
                int tab = line.lastIndexOf('\t');
                expected.put(line.substring(0, tab), line.substring(tab + 1));
            }
            var differing = expected.keySet().stream().filter(k -> !expected.get(k).equals(digests.get(k))).limit(20).toList();
            assertThat(differing).as("prompts that differ from the baseline").isEmpty();
            assertThat(digests.keySet()).isEqualTo(expected.keySet());
        }
    }
}
