package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.SpecificationReadingCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.goal.SeedRequirements;
import com.walpro.autobuilder.run.goal.SeedObligationsFile;
/**
 * T4-CQ: the obligations file is generated with its markers, and never over a usable file.
 * Invented wording; the answer shapes are the ones the local model gave on 2026-09-24.
 */
class SeedObligationsGeneratorTest {

    private static final String SEED = "OBJECTIVE: every widget route is covered by a test, and the suite passes.";

    @Test
    void checkIsDroppedRuleKeptAndABareGateLineCarriesTheMarkersOwnClaim() {
        List<String> lines = lines("""
                check: Every widget route is covered by a test.
                rule: Work inside the project as it is.
                gate: tests
                gate: The whole widget suite passes.
                """);

        assertThat(lines).containsExactly(
                "Every widget route is covered by a test.",
                "rule: Work inside the project as it is.",
                "gate: tests " + SeedObligationsGenerator.TEST_GATE_CLAIM,
                "gate: tests The whole widget suite passes.");
    }

    /** An unknown prefix can only add a question at closure, never remove one. */
    @Test
    void aLineWithNoKnownPrefixStaysAnObligation() {
        assertThat(lines("- must: The widget total is shown.\n\n1. rule: Be kind."))
                .containsExactly("must: The widget total is shown.", "rule: Be kind.");
    }

    @Test
    void writesAMarkedFileTheReadersUnderstand() throws Exception {
        FileService files = mock(FileService.class);
        when(files.exists(SeedObligationsFile.PATH)).thenReturn(false);
        var generator = generator(answering("""
                check: Every widget route is covered by a test.
                rule: Work inside the project as it is.
                gate: tests The whole suite passes.
                """), files);

        generator.ensureFor(SEED);

        var written = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(files).writeFile(eq(SeedObligationsFile.PATH), written.capture());
        assertThat(SeedObligationsFile.read(written.getValue(), SEED).state())
                .isEqualTo(SeedObligationsFile.State.PRISTINE);
        assertThat(SeedRequirements.verifiableObligationsOrSplit(SEED, written.getValue()))
                .containsExactly("Every widget route is covered by a test.");
        assertThat(SeedRequirements.answeredByGate(SEED, written.getValue(), SeedRequirements.GATE_TESTS))
                .containsExactly("The whole suite passes.");
    }

    @Test
    void aHandEditedFileIsNeverRegenerated() throws Exception {
        String edited = SeedObligationsFile.render(SEED, List.of("Every widget route is covered by a test."))
                + "rule: An operator's own line.\n";
        FileService files = mock(FileService.class);
        when(files.exists(SeedObligationsFile.PATH)).thenReturn(true);
        when(files.readFile(SeedObligationsFile.PATH)).thenReturn(edited);
        LLMClient llm = mock(LLMClient.class);

        generator(llm, files).ensureFor(SEED);

        verify(llm, never()).ask(any());
        verify(files, never()).writeFile(anyString(), anyString());
    }

    /** Closure would have nothing to ask: the derived split is the safer answer. */
    @Test
    void aSplitWithNoCheckableLineIsNotWritten() throws Exception {
        FileService files = mock(FileService.class);
        when(files.exists(SeedObligationsFile.PATH)).thenReturn(false);

        generator(answering("rule: Work carefully.\ngate: tests"), files).ensureFor(SEED);

        verify(files, never()).writeFile(anyString(), anyString());
    }

    private static SeedObligationsGenerator generator(LLMClient llm, FileService files) {
        return new SeedObligationsGenerator(new BuiltInSpecificationReader(llm), CapabilityRunner.unrecorded(), files);
    }

    /** The lines written for {@code reply}. */
    private static List<String> lines(String reply) {
        try {
            FileService files = mock(FileService.class);
            generator(answering(reply + "\ncheck: every widget route is covered by a test, and the suite passes"), files).ensureFor(SEED);
            var written = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(files).writeFile(eq(SeedObligationsFile.PATH), written.capture());
            var all = written.getValue().lines().filter(l -> !l.startsWith("#") && !l.isBlank()).toList();
            return all.subList(0, all.size() - 1);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** T4-ME: another reader's obligations are written with the file's markers; one that fails leaves no file. */
    @Test
    void anotherReadersObligationsAreWritten_andAWithdrawnOneLeavesTheDerivedSplit() throws Exception {
        var reader = mock(SpecificationReadingCapability.class);
        when(reader.descriptor()).thenReturn(new BuiltInSpecificationReader(mock(LLMClient.class)).descriptor());
        when(reader.execute(any(), any())).thenReturn(
                new CapabilityResult.Success<>(new SpecificationReadingCapability.Read(List.of(
                        new SpecificationReadingCapability.Obligation(SpecificationReadingCapability.Kind.CHECK,
                                "every widget route is covered by a test"),
                        new SpecificationReadingCapability.Obligation(SpecificationReadingCapability.Kind.RULE, "Be kind."),
                        new SpecificationReadingCapability.Obligation(SpecificationReadingCapability.Kind.TESTS_PASS, "the suite passes"))),
                        List.of(), java.util.Map.of()),
                new CapabilityResult.Failure<>("NOT_SELECTABLE", "specification-reading is REVOKED", false));
        FileService files = mock(FileService.class);
        var generator = new SeedObligationsGenerator(reader, CapabilityRunner.unrecorded(), files);

        generator.ensureFor(SEED);
        generator.ensureFor(SEED);

        var written = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(files).writeFile(eq(SeedObligationsFile.PATH), written.capture());
        assertThat(written.getValue().lines().filter(l -> !l.startsWith("#") && !l.isBlank())).containsExactly(
                "every widget route is covered by a test", "rule: Be kind.", "gate: tests the suite passes");
    }

    private static LLMClient answering(String content) {
        ChatResponse body = mock(ChatResponse.class);
        when(body.getFirstContent()).thenReturn(content);
        LLMClient llm = mock(LLMClient.class);
        when(llm.ask(any())).thenReturn(ResponseEntity.ok(body));
        return llm;
    }

    /** A split without the objective is asked for once more, and the better answer is written. */
    @Test
    void aSplitWithoutTheObjectiveIsAskedAgain() throws Exception {
        FileService files = mock(FileService.class);
        when(files.exists(SeedObligationsFile.PATH)).thenReturn(false);
        LLMClient llm = answeringInTurn(
                "check: The widget page loads.",
                "check: Every widget route is covered by a test.\ngate: tests The suite passes.");

        generator(llm, files).ensureFor(SEED);

        verify(llm, org.mockito.Mockito.times(2)).ask(any());
        var written = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(files).writeFile(eq(SeedObligationsFile.PATH), written.capture());
        assertThat(written.getValue()).contains("Every widget route is covered by a test.")
                .doesNotContain("The widget page loads.");
    }

    /** Still missing after the retry: the seed's own words are added as an ordinary check. */
    @Test
    void anObjectiveTheModelKeepsDroppingIsAddedInTheSeedsOwnWords() throws Exception {
        FileService files = mock(FileService.class);
        when(files.exists(SeedObligationsFile.PATH)).thenReturn(false);
        LLMClient llm = answeringInTurn("check: The widget page loads.", "check: The widget page loads.");

        generator(llm, files).ensureFor(SEED);

        var written = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(files).writeFile(eq(SeedObligationsFile.PATH), written.capture());
        assertThat(SeedObligationsFile.obligationsFrom(SeedObligationsFile.read(written.getValue(), SEED)).orElseThrow())
                .containsExactly("The widget page loads.", "every widget route is covered by a test", "the suite passes");
    }

    private static LLMClient answeringInTurn(String first, String second) {
        ChatResponse a = mock(ChatResponse.class);
        when(a.getFirstContent()).thenReturn(first);
        ChatResponse b = mock(ChatResponse.class);
        when(b.getFirstContent()).thenReturn(second);
        LLMClient llm = mock(LLMClient.class);
        when(llm.ask(any())).thenReturn(ResponseEntity.ok(a), ResponseEntity.ok(b));
        return llm;
    }

    @Test
    void aReverseEngineeredSeedsContextLinesAreNotSplitIntoObligations() {
        String seed = """
                What it is: Codes for parcels.
                How it is used: library-style.

                Declared: constant Dial.LETTERS = "ACEGK"
                Dial.code:
                In short: Dial.code makes a code.
                - Dial.code returns a letter [k1]
                """;
        String given = SeedObligationsGenerator.withoutContext(seed);
        org.assertj.core.api.Assertions.assertThat(given).doesNotContain("What it is", "How it is used", "Declared", "In short", "ACEGK");
        org.assertj.core.api.Assertions.assertThat(given).contains("Dial.code:\n- Dial.code returns a letter [k1]");
    }
}
