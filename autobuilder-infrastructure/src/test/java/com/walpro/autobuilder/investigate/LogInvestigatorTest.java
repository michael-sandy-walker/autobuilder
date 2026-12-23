package com.walpro.autobuilder.investigate;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.InvestigationCapability;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Answer;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Answered;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Place;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Probe;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Request;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Work;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-EE: the probe loop -- each probe answered from the log, the answer returned with the steps behind it. */
class LogInvestigatorTest {

    private static final List<String> LOG = List.of(
            "alpha starts",
            "Widget.java: cannot find symbol frob",
            "beta",
            "Widget.java: cannot find symbol frob",
            "gamma ends");

    private final LLMClient llm = mock(LLMClient.class);

    private void replies(String... texts) {
        List<ResponseEntity<ChatResponse>> rs = new ArrayList<>();
        for (String t : texts) {
            ChatResponse r = new ChatResponse();
            ChatResponse.Choice c = new ChatResponse.Choice();
            c.setMessage(new Message("assistant", t));
            r.setChoices(List.of(c));
            rs.add(ResponseEntity.ok(r));
        }
        var stub = when(llm.ask(anyList()));
        stub.thenReturn(rs.get(0), rs.subList(1, rs.size()).toArray(ResponseEntity[]::new));
    }

    @Test
    void probesUntilAnAnswer_andKeepsEveryStepBesideIt() {
        replies("#Probe search app.log cannot find symbol",
                "#Probe read app.log 1 3",
                "#Answer\nWidget.java failed twice on frob (lines 2 and 4).");

        var result = LogInvestigator.over(llm).investigate("What failed?", Map.of("app.log", LOG), null, 5, null);

        assertThat(result.answered()).isTrue();
        assertThat(result.answer()).isEqualTo("Widget.java failed twice on frob (lines 2 and 4).");
        assertThat(result.steps()).extracting(LogInvestigator.Step::probe)
                .containsExactly("#Probe search app.log cannot find symbol", "#Probe read app.log 1 3");
        assertThat(result.steps().get(0).result()).contains("2 matching lines", "2: Widget.java", "4: Widget.java");
        assertThat(result.steps().get(1).result()).contains("1: alpha starts", "3: beta").doesNotContain("4:");
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachResultReachesTheModel_withTheProbesLeft() {
        replies("#Probe count app.log frob", "#Answer\ntwo");
        LogInvestigator.over(llm).investigate("How many?", Map.of("app.log", LOG), null, 4, null);

        ArgumentCaptor<List<Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(llm, times(2)).ask(sent.capture());
        List<Message> second = sent.getAllValues().get(1);
        assertThat(second.get(1).getContent()).contains("How many?", "app.log -- 5 lines", "4 probes");
        assertThat(second.get(second.size() - 1).getContent()).contains("2 matching lines.", "(3 probes left)");
    }

    /** T4-EI: another project's files with no logs -- the instructions and the opening speak of files only. */
    @Test
    @SuppressWarnings("unchecked")
    void aProjectWithoutLogsIsProbedAsFilesOnly(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tree) throws Exception {
        java.nio.file.Files.writeString(tree.resolve("Store.java"), "class Store { long nextId; }\n");
        replies("#Probe find nextId", "#Answer\nStore counts ids in nextId (Store.java:1).");

        var result = LogInvestigator.over(llm).investigate("How are ids given?", Map.of(), tree, 3, null);

        assertThat(result.answer()).isEqualTo("Store counts ids in nextId (Store.java:1).");
        ArgumentCaptor<List<Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(llm, times(2)).ask(sent.capture());
        List<Message> first = sent.getAllValues().get(0);
        assertThat(first.get(0).getContent()).startsWith("You answer a question about a software project by reading its FILES")
                .contains("#Probe open").doesNotContain("#Probe search", "LOGS");
        assertThat(first.get(1).getContent()).contains("How are ids given?", "THE PROJECT NOW: 1 files").doesNotContain("THE LOGS");
        assertThat(result.steps().get(0).result()).contains("Store.java");
    }

    /** T4-MK: an answer says what it was read from, so a reader can tell whether two answers read the same tree. */
    @Test
    void anAnswerNamesTheTreeItReadByDigestAndEachLogByLength(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tree)
            throws Exception {
        java.nio.file.Files.writeString(tree.resolve("Store.java"), "class Store { long nextId; }\n");
        replies("#Answer\nids come from nextId", "#Answer\nids come from nextId", "#Answer\nids come from a sequence");
        var investigator = LogInvestigator.over(llm);

        var first = investigator.investigate("How are ids given?", Map.of("app.log", LOG), tree, 3, null);
        var same = investigator.investigate("How are ids given?", Map.of("app.log", LOG), tree, 3, null);
        java.nio.file.Files.writeString(tree.resolve("Store.java"), "class Store { Sequence ids; }\n");
        var changed = investigator.investigate("How are ids given?", Map.of("app.log", LOG), tree, 3, null);

        assertThat(first.source()).contains("the project's files as they are now (1 files, digest ")
                .contains("app.log (5 lines)");
        assertThat(same.source()).isEqualTo(first.source());
        assertThat(changed.source()).isNotEqualTo(first.source());
        assertThat(LogInvestigator.over(llm).investigate("q", Map.of(), null, 1, null).source()).isNull();
    }

    @Test
    void probesRunOut_thenOneLastCallAsksForTheAnswer() {
        replies("#Probe count app.log alpha", "#Probe count app.log beta", "#Answer\nalpha and beta once each");

        var result = LogInvestigator.over(llm).investigate("q", Map.of("app.log", LOG), null, 2, null);

        assertThat(result.steps()).hasSize(2);
        assertThat(result.answered()).isTrue();
        assertThat(result.answer()).isEqualTo("alpha and beta once each");
    }

    @Test
    void noAnswerAfterTheBudget_isReportedUnanswered() {
        replies("#Probe count app.log alpha", "still thinking");

        var result = LogInvestigator.over(llm).investigate("q", Map.of("app.log", LOG), null, 1, null);

        assertThat(result.answered()).isFalse();
        assertThat(result.answer()).isNull();
    }

    @Test
    void malformedProbesAreAnsweredWithWhatWasWrong() {
        Map<String, List<String>> logs = Map.of("app.log", LOG);
        assertThat(FileSearch.run("search", "other.log x", logs, null)).contains("no log named other.log", "app.log");
        assertThat(FileSearch.run("search", "app.log (unclosed", logs, null)).contains("does not compile");
        assertThat(FileSearch.run("read", "app.log two lines", logs, null)).contains("two line numbers");
        assertThat(FileSearch.run("read", "app.log 9 12", logs, null)).contains("only 5 lines");
        assertThat(FileSearch.run("search", "app.log \"symbol frob\"", logs, null)).contains("2 matching lines");
        assertThat(FileSearch.run("search", "app.log zzz", logs, null)).isEqualTo("No line matches.");
    }

    @Test
    void treeProbesReadTheProjectAsItIsNow(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.createDirectories(root.resolve("src/main/java/a"));
        java.nio.file.Files.writeString(root.resolve("src/main/java/a/Widget.java"), "class Widget {\n  int frob() { return 1; }\n}\n");
        java.nio.file.Files.createDirectories(root.resolve("target/classes"));
        java.nio.file.Files.writeString(root.resolve("target/classes/Stale.java"), "int frob() { return 0; }\n");
        ProjectTree tree = new ProjectTree(root);
        Map<String, List<String>> logs = Map.of("app.log", LOG);

        assertThat(FileSearch.run("files", "Widget", logs, tree)).contains("1 matching paths", "src/main/java/a/Widget.java");
        assertThat(FileSearch.run("find", "frob", logs, tree))
                .contains("1 matching lines", "src/main/java/a/Widget.java:2: int frob() { return 1; }")
                .doesNotContain("Stale");
        assertThat(FileSearch.run("open", "src/main/java/a/Widget.java 2 3", logs, tree))
                .isEqualTo("2:   int frob() { return 1; }\n3: }\n");
        assertThat(FileSearch.run("open", "src/main/java/a/Widget.java", logs, tree)).startsWith("1: class Widget {");
        assertThat(FileSearch.run("open", "../outside.txt 1 2", logs, tree)).contains("no readable project file");
        assertThat(FileSearch.run("open", "Nope.java 1 2", logs, tree)).contains("#Probe files");
        assertThat(FileSearch.run("find", "frob", logs, null)).contains("only the logs");
    }

    @Test
    void theInstructionsNameTheProjectOnlyWhenThereIsOne() {
        assertThat(BuiltInInvestigator.system(true)).contains("AS THEY ARE NOW", "#Probe open", "as it was when it was logged");
        assertThat(BuiltInInvestigator.system(false)).doesNotContain("#Probe open", "#Probe find").contains("#Probe search");
    }

    @Test
    void largeResultsAreBounded() {
        List<String> big = IntStream.rangeClosed(1, 500).mapToObj(i -> "hit " + i + " " + "x".repeat(400)).toList();
        Map<String, List<String>> logs = Map.of("big.log", big);

        String search = FileSearch.run("search", "big.log hit", logs, null);
        assertThat(search).startsWith("500 matching lines, the first");
        assertThat(search.length()).isLessThan(FileSearch.MAX_RESULT_CHARS + 2 * FileSearch.MAX_LINE_CHARS);
        String read = FileSearch.run("read", "big.log 1 500", logs, null);
        assertThat(Arrays.stream(read.split("\n")).count()).isLessThanOrEqualTo(FileSearch.MAX_READ_LINES);
        assertThat(read).contains(" ...");
    }

    /** T4-ME: another investigator answers; an objection goes to it with its earlier work, and the host's own question is an attempt. */
    @Test
    void anotherInvestigatorIsAskedAgainWithItsEarlierWorkAndTheObjection() {
        var asked = new ArrayList<Request>();
        var investigator = mock(InvestigationCapability.class);
        when(investigator.descriptor()).thenReturn(new BuiltInInvestigator(llm).descriptor());
        when(investigator.execute(any(), any())).thenAnswer(call -> {
            asked.add(call.getArgument(0));
            var work = new Work(List.of(new Probe("look " + asked.size(), "seen")), "app.log", 1, List.of("my notes"));
            return new CapabilityResult.Success<Answer>(new Answered("answer " + asked.size(),
                    List.of(new Place("app.log", 2, 4)), work), List.of(), Map.of());
        });
        var host = new LogInvestigator(investigator);
        var attempts = new ArrayList<CapabilityRunner.Scope>();
        var withheld = new java.util.concurrent.atomic.AtomicReference<String>();
        host.setRunner(new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope, Predicate<O> usable) {
                attempts.add(scope);
                return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
            }

            @Override
            public Optional<String> withheld(Capability<?, ?> capability) {
                return Optional.ofNullable(withheld.get());
            }
        });

        var result = host.investigate("What failed?", Map.of("app.log", LOG), null, 5, "c",
                answer -> answer.equals("answer 1") ? "line 3 says otherwise" : null, 2);

        assertThat(result.answer()).isEqualTo("answer 2");
        assertThat(result.places()).containsExactly(new Place("app.log", 2, 4));
        assertThat(asked).hasSize(2);
        assertThat(asked.get(0).objection()).isNull();
        assertThat(asked.get(1).objection().text()).isEqualTo("line 3 says otherwise");
        assertThat(asked.get(1).objection().earlier().work().transcript()).containsExactly("my notes");
        assertThat(attempts).as("asked by a caller of its own record").isEmpty();

        var scope = new CapabilityRunner.Scope("c", List.of("goal"));
        host.investigateFor(scope, "What failed?", Map.of("app.log", LOG), null, 5);
        assertThat(attempts).containsExactly(scope);

        withheld.set("investigation is SUSPENDED in the project journal");
        assertThat(host.investigate("What failed?", Map.of("app.log", LOG), null, 5, "c").answered()).isFalse();
        assertThat(asked).hasSize(3);
    }
}
