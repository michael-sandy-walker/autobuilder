package com.walpro.autobuilder.port;

import com.walpro.autobuilder.testsupport.SourceRoots;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeService;
import com.walpro.autobuilder.build.PackageFragmentationCheck;
import com.walpro.autobuilder.build.inject.CompileFixInjector;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * T4-MI: a capability works against another implementation of its port -- hand-written here, not a mock of the
 * class the port was cut from -- and the ports themselves name no implementation.
 */
class PortsTest {

    @TempDir
    Path project;

    /** A model that answers every conversation with the same text, and remembers what it was asked. */
    static final class ScriptedModel implements ModelPort {
        final List<List<Message>> asked = new ArrayList<>();
        private final String answer;

        ScriptedModel(String answer) {
            this.answer = answer;
        }

        public String model() {
            return "scripted";
        }

        public ResponseEntity<ChatResponse> ask(List<Message> conversation) {
            return ask(conversation, null);
        }

        public ResponseEntity<ChatResponse> ask(List<Message> conversation, String effort) {
            asked.add(List.copyOf(conversation));
            var choice = new ChatResponse.Choice();
            choice.setMessage(new Message("assistant", answer));
            var response = new ChatResponse();
            response.setChoices(List.of(choice));
            return ResponseEntity.ok(response);
        }

        public Duration longestAsk() {
            return Duration.ofSeconds(1);
        }
    }

    /** A build tool that compiles nothing and reports every tree it was given as building cleanly. */
    static final class RecordingBuildTool implements BuildTool {
            @Override
            public java.time.Duration longestBuild() {
                return java.time.Duration.ofSeconds(1);
            }

        final List<Path> trees = new ArrayList<>();
        final List<Boolean> candidatePresent = new ArrayList<>();

        public boolean isEnabled() {
            return true;
        }

        public BuildOutcome executeIn(String tree, String cycleId, String command) {
            trees.add(Path.of(tree));
            candidatePresent.add(Files.exists(Path.of(tree).resolve("src/main/java/App.java")));
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "recorded", cycleId);
        }
    }

    @Test
    void theRoleInvokerAsksWhicheverModelItIsGiven() {
        var model = new ScriptedModel("ANSWER: 42");

        var result = new LLMAgentProtocolInvoker().callWithValidation(
                model, "system", "user", c -> c.startsWith("ANSWER:"), c -> c.substring("ANSWER:".length()).trim());

        assertThat(result.success()).isTrue();
        assertThat(result.outcome()).isEqualTo("42");
        assertThat(model.asked).hasSize(1);
        assertThat(model.asked.get(0)).extracting(Message::getContent).containsExactly("system", "user");
    }

    @Test
    void theCompileProbeBuildsWithWhicheverBuildToolItIsGiven() throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        Files.createDirectories(project.resolve("output"));
        var tool = new RecordingBuildTool();
        var probe = new CompileProbeService(files, new MergeRollbackService(), com.walpro.autobuilder.build.TreeCompiler.unrecorded(tool), mock(CompileFixInjector.class),
                new PackageFragmentationCheck(files));
        var context = CycleContextData.builder().cycleName("cycle-port").outputPath("output")
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/main/java/App.java", "class App {}")), List.of(), "c", ""))
                .build();

        var result = probe.probeIsolated(context, false);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(tool.candidatePresent).containsExactly(true);
        assertThat(tool.trees).allSatisfy(tree -> assertThat(tree).doesNotExist());
        assertThat(project.resolve("output/src/main/java/App.java")).doesNotExist();
    }

    @Test
    void thePortsNameNoImplementation() throws Exception {
        Pattern implementations = Pattern.compile(
                "import com\\.walpro\\.autobuilder\\.(client\\.LLMClient|core\\.build\\.BuildExecutor"
                        + "|core\\.services\\.|core\\.grounding\\.|protocol\\.)");
        try (var sources = Files.list(SourceRoots.main("com/walpro/autobuilder/port"))) {
            for (Path source : sources.toList()) {
                assertThat(implementations.matcher(Files.readString(source)).find())
                        .as(source.getFileName() + " imports an implementation").isFalse();
            }
        }
    }
}
