package com.walpro.autobuilder.protocol.analysis;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.walpro.autobuilder.agent.analysis.AnalysisLLMAdapter;
import com.walpro.autobuilder.agent.shared.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.agent.shared.LLMResponseResult;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.config.SystemCapabilityManifest;
import com.walpro.autobuilder.core.grounding.SymbolGroundingService;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.graph.query.GraphQueryResult;
import com.walpro.autobuilder.graph.query.GraphQueryService;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4-ME instrument: the analysis prompts (system prompt, first ask, second ask after a graph query) rendered from every
 * archived cycle state under a corpus root ({@code data/<target>/checkpoints/<cycle>/context.json}) through the real
 * code path, with the model, the graph and the capability manifest stood in. It runs only when
 * {@code -Danalysis.prompt.corpus=<root>} names a corpus: {@code -Danalysis.prompt.record=<file>} writes the digests,
 * {@code -Danalysis.prompt.baseline=<file>} requires every digest to equal the recorded one.
 */
@EnabledIfSystemProperty(named = "analysis.prompt.corpus", matches = ".+")
class AnalysisPromptCorpusCheck {
    private static final JsonMapper JSON = JsonMapper.builder().findAndAddModules()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    private static final String QUERY = "#GraphQuery\nType: DIAGNOSTIC_SCAN\nLimit: 10\n";
    private static final String GRAPH_BLOCK = "--- STAND-IN GRAPH RESULT ---\nrow 1\n";

    /** The prompts one analysis sends for this state: system, first ask, system, second ask. */
    static List<String> prompts(CycleContextData context) {
        List<String> sent = new ArrayList<>();
        var invoker = mock(LLMAgentProtocolInvoker.class);
        when(invoker.callWithValidation(any(), anyString(), anyString(), any(), any())).thenAnswer(call -> {
            sent.add(call.getArgument(1));
            sent.add(call.getArgument(2));
            return sent.size() == 2 ? LLMResponseResult.success(QUERY, QUERY) : LLMResponseResult.failure("", "stand-in");
        });
        var graph = mock(GraphQueryService.class);
        when(graph.execute(any(), any())).thenAnswer(call -> new GraphQueryResult(call.getArgument(0), GRAPH_BLOCK, null));
        var manifest = mock(SystemCapabilityManifest.class);
        when(manifest.render()).thenReturn("--- STAND-IN CAPABILITY MANIFEST ---");
        var grounding = mock(SymbolGroundingService.class);
        when(grounding.refreshGoalAnnotations(any())).thenAnswer(call -> call.getArgument(0));
        new AnalysisLLMAdapter(mock(LLMClient.class), invoker, graph, manifest, grounding).analyze(context);
        return sent;
    }

    @Test
    void promptsMatchTheRecordedDigests() throws Exception {
        var root = Path.of(System.getProperty("analysis.prompt.corpus"));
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
            List<String> sent = prompts(context);
            for (int i = 0; i < sent.size(); i++) {
                String variant = key + " part=" + i;
                digests.put(variant, HashingUtils.hashSha256(sent.get(i)));
                var dump = System.getProperty("analysis.prompt.dump");
                if (dump != null) {
                    var file = Path.of(dump).resolve(variant.replaceAll("[^A-Za-z0-9=.-]", "_") + ".txt");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, sent.get(i));
                }
            }
        }
        assertThat(states).isNotEmpty();
        var record = System.getProperty("analysis.prompt.record");
        if (record != null) {
            Files.write(Path.of(record), digests.entrySet().stream().map(e -> e.getKey() + "\t" + e.getValue()).toList());
        }
        var baseline = System.getProperty("analysis.prompt.baseline");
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
