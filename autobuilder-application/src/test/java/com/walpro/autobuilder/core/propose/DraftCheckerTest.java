package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.investigate.LogInvestigator;
/**
 * T4-FA: a draft's outcome is accepted only when what it cites holds in the source it names -- a quote must be
 * there, words said to be missing must not be. The cases are the two faults measured on 2026-11-18.
 */
class DraftCheckerTest {

    private static final com.walpro.autobuilder.core.decisions.DecisionRecord.Run RUN =
            new com.walpro.autobuilder.core.decisions.DecisionRecord.Run("p", null, "2026-11-21T10:00:00Z", null, null);

    private static final List<String> DIGEST = List.of(
            "TICKET (the operator's text the run was given):",
            "Keep the ledger's order. The one class to change is StuckLedger.",
            "Write the tests yourself.");
    private static final List<String> LOG = List.of(
            "21:56 OBJECTIVE MET -- the whole suite passes on the tree as merged",
            "21:57 goal fulfilled");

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
        when(llm.ask(anyList())).thenReturn(rs.get(0), rs.subList(1, rs.size()).toArray(ResponseEntity[]::new));
    }

    private DraftChecker.Sources sources(Path tree, String outcome) {
        return new DraftChecker.Sources(Map.of("digest.txt", DIGEST, "autobuilder.log", LOG), tree, null, outcome);
    }

    @Test
    void wordsSaidToBeMissingThatAreThere_goBackWithTheLine_andTheCorrectedResultStands() {
        replies("""
                        #Answer
                        OUTCOME: DROP
                        RESTS ON:
                        - digest.txt 1: "TICKET (the operator's text the run was given):"
                        NOT IN:
                        - digest.txt: "The one class to change is StuckLedger"
                        REASON: the ticket never says so.""",
                """
                        #Answer
                        OUTCOME: KEEP
                        RESTS ON:
                        - digest.txt 2: "The one class to change is **StuckLedger**."
                        NOT IN:
                        REASON: the ticket names one class; the loop extracted another file.""");

        var v = new DraftChecker(LogInvestigator.over(llm)).check("draft", sources(null, null), null);

        assertThat(v.outcome()).isEqualTo(DraftChecker.Outcome.KEEP);
        assertThat(v.objections()).singleElement().asString()
                .contains("does not contain", "but it does, at line 2", "The one class to change is StuckLedger");
        assertThat(v.restsOn()).singleElement().satisfies(c -> {
            assertThat(c.holds()).isTrue();
            assertThat(c.line()).isEqualTo(2);
        });
        assertThat(v.investigation().steps()).extracting(LogInvestigator.Step::probe).contains("(answer not accepted)");
    }

    /** The measured case: the words were looked for in the decisions, but the run's summary holds them. */
    @Test
    void wordsMissingFromTheSourceNamedButInAnother_areShownWhereTheyAre_evenAfterTheProbesRanOut() {
        replies("#Probe search autobuilder.log StuckLedger",
                """
                        #Answer
                        OUTCOME: DROP
                        RESTS ON:
                        - autobuilder.log 2: "21:57 goal fulfilled"
                        NOT IN:
                        - roadmap.md: "The one class to change is StuckLedger"
                        REASON: no source holds the ticket's words.""",
                """
                        #Answer
                        OUTCOME: KEEP
                        RESTS ON:
                        - digest.txt 2: "The one class to change is StuckLedger."
                        REASON: it does.""");
        var in = new DraftChecker.Sources(Map.of("digest.txt", DIGEST, "autobuilder.log", LOG,
                "roadmap.md", List.of("- [x] T1: something else")), null, "roadmap.md", null);
        var inv = LogInvestigator.over(llm).investigate("q", in.sources(), null, 1, null,
                a -> DraftChecker.objection(DraftChecker.parse(a), in), 2);

        assertThat(inv.answer()).startsWith("OUTCOME: KEEP");
        assertThat(inv.steps()).last().satisfies(s -> assertThat(s.result())
                .contains("is not in roadmap.md, but it is in digest.txt at line 2"));
    }

    @Test
    void aResultThatStillCitesWhatIsNotThere_isUnchecked_andTheDraftIsNotDropped() {
        String invented = """
                #Answer
                OUTCOME: DROP
                RESTS ON:
                - autobuilder.log 9: "the external check was wrong"
                REASON: the loop says so.""";
        replies(invented, invented, invented);

        var v = new DraftChecker(LogInvestigator.over(llm)).check("draft", sources(null, null), null);

        assertThat(v.outcome()).isEqualTo(DraftChecker.Outcome.UNCHECKED);
        assertThat(v.kept()).isTrue();
        assertThat(v.objections()).hasSize(DraftChecker.MAX_OBJECTIONS)
                .allSatisfy(o -> assertThat(o).contains("is not in autobuilder.log"));
    }

    @Test
    void aQuoteFromAProjectFile_isLookedUpInTheFileAsItIsNow_evenCitedWithoutItsDirectories(@TempDir Path tree)
            throws Exception {
        Path f = tree.resolve("src/test/java/x/LabelSpecTest.java");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "class LabelSpecTest {\n  void t() { assertThat(pantry.labelOf(\"EA-1\")).isEqualTo(\"Flour\"); }\n}\n");
        replies("""
                #Answer
                OUTCOME: KEEP
                RESTS ON:
                - LabelSpecTest.java 2: "assertThat(pantry.labelOf("EA-1")).isEqualTo("Flour")"
                REASON: the test value-asserts.""");

        var v = new DraftChecker(LogInvestigator.over(llm)).check("draft", sources(tree, null), null);

        assertThat(v.outcome()).isEqualTo(DraftChecker.Outcome.KEEP);
        assertThat(v.objections()).isEmpty();
        assertThat(v.restsOn().get(0).holds()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theOutsideResultIsAFixedFact_andItsAbsenceIsSaid() {
        replies("#Answer\nOUTCOME: KEEP\nRESTS ON:\n- autobuilder.log 2: \"21:57 goal fulfilled\"\nREASON: r");
        new DraftChecker(LogInvestigator.over(llm)).check("the draft text", sources(null, "SMOKE: 2/14"), null);
        ArgumentCaptor<List<Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(llm).ask(sent.capture());
        String opening = sent.getValue().get(1).getContent();
        assertThat(opening).contains("FIXED FACT", "SMOKE: 2/14", "Never drop a draft because the loop's own log",
                "the draft text", "OUTCOME: KEEP or CORRECT or DROP");

        assertThat(DraftChecker.question("d", sources(null, null))).contains("No yardstick result was recorded")
                .doesNotContain("FIXED FACT");
    }

    @Test
    void parsesTheFormLooselyAsModelsWriteIt() {
        var p = DraftChecker.parse("""
                **OUTCOME:** CORRECT
                **RESTS ON:**
                * `autobuilder.log`:1: "OBJECTIVE MET ... as merged"
                - digest.txt line 3: Write the tests yourself.
                NOT IN:
                REASON: half right.
                CORRECTED: the gate read the loop's own suite only.""");
        assertThat(p.outcome()).isEqualTo(DraftChecker.Outcome.CORRECT);
        assertThat(p.restsOn()).extracting(DraftChecker.Citation::source).containsExactly("autobuilder.log", "digest.txt");
        assertThat(p.restsOn()).extracting(DraftChecker.Citation::line).containsExactly(1, 3);
        assertThat(p.notIn()).isEmpty();
        assertThat(p.corrected()).isEqualTo("the gate read the loop's own suite only.");
        assertThat(DraftChecker.objection(p, sources(null, null))).isNull();
    }

    @Test
    void anItemSayingNone_isAnEmptySection_notACitationOfASourceNamedNone() {
        for (String empty : new String[]{"- (none)", "- None.", "(none)", "* n/a", "- [nothing]"}) {
            var p = DraftChecker.parse("""
                    OUTCOME: DROP
                    RESTS ON:
                    - autobuilder.log 2: "21:57 goal fulfilled"
                    NOT IN:
                    %s
                    REASON: r""".formatted(empty));
            assertThat(p.notIn()).as(empty).isEmpty();
            assertThat(DraftChecker.objection(p, sources(null, null))).as(empty).isNull();
        }
        // a real source whose name merely starts with "none" is still a citation
        assertThat(DraftChecker.parse("""
                OUTCOME: DROP
                NOT IN:
                - nonexistent.log: "x"
                REASON: r""").notIn()).hasSize(1);
    }

    @Test
    void severalQuotesInOneItem_areEachLookedUp_andOnlyADropIsToldWhereMissingWordsAre() {
        String answer = """
                OUTCOME: %s
                RESTS ON:
                - autobuilder.log 2: "21:57 goal fulfilled"
                NOT IN:
                - autobuilder.log: "The one class to change is StuckLedger", "nothing like this anywhere"
                REASON: r""";
        var drop = DraftChecker.parse(answer.formatted("DROP"));
        assertThat(drop.notIn()).extracting(DraftChecker.Citation::text)
                .containsExactly("The one class to change is StuckLedger", "nothing like this anywhere");
        assertThat(DraftChecker.objection(drop, sources(null, null))).contains("but it is in digest.txt at line 2");
        assertThat(DraftChecker.objection(DraftChecker.parse(answer.formatted("KEEP")), sources(null, null))).isNull();
    }

    /** T4-FB: one checked draft, one entry -- kept as a proposal, the checker's outcome and objections beside it. */
    @Test
    void checkingADraftRecordsExactlyOneDecision_andTheCheckerAnnotatesWithoutDropping(@TempDir Path project) {
        replies("""
                        #Answer
                        OUTCOME: DROP
                        RESTS ON:
                        - autobuilder.log 9: "the external check was wrong"
                        REASON: r""",
                """
                        #Answer
                        OUTCOME: DROP
                        RESTS ON:
                        - autobuilder.log 2: "21:57 goal fulfilled"
                        REASON: the loop finished.""");
        var record = new com.walpro.autobuilder.core.decisions.DecisionRecord(project);

        var v = new DraftChecker(LogInvestigator.over(llm)).checkAndRecord("Closure ignores the spec", java.util.List.of("T1-GS"), "the draft",
                "{\"title\": \"the draft\", \"tier\": \"T1\"}", sources(null, null), null, record, RUN).result();

        assertThat(v.outcome()).isEqualTo(DraftChecker.Outcome.DROP);
        assertThat(record.entries()).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(com.walpro.autobuilder.core.decisions.DecisionRecord.Kind.DRAFT_CHECKED);
            assertThat(e.on()).isEqualTo("Closure ignores the spec");
            assertThat(e.decision()).isEqualTo(DraftChecker.KEPT + "{\"title\": \"the draft\", \"tier\": \"T1\"}");
            assertThat(e.checker().outcome()).isEqualTo("DROP");
            assertThat(e.checker().objections()).singleElement().asString().contains("is not in autobuilder.log");
            assertThat(e.read()).singleElement().satisfies(r -> assertThat(r.holds()).isTrue());
            assertThat(e.run()).isEqualTo(RUN);
            assertThat(e.tickets()).containsExactly("T1-GS");
        });
    }

    /** Measured 2026-11-21 (the first reviewed entry): "not in project" was neither checked nor shown as unchecked. */
    @Test
    void aClaimOfAbsenceAboutASourceThatDoesNotExist_isSentBack_andNeverRecordedAsHolding(@TempDir Path project) {
        String answer = """
                #Answer
                OUTCOME: DROP
                RESTS ON:
                - autobuilder.log 2: "21:57 goal fulfilled"
                NOT IN:
                - project: "The one class to change is StuckLedger"
                REASON: r""";
        assertThat(DraftChecker.objection(DraftChecker.parse(answer.substring(answer.indexOf("OUTCOME"))),
                sources(null, null))).contains("There is no source named project");

        replies(answer, answer, answer);
        var record = new com.walpro.autobuilder.core.decisions.DecisionRecord(project);
        var v = new DraftChecker(LogInvestigator.over(llm)).checkAndRecord("t", List.of(), "d", null, sources(null, null), null, record, RUN).result();

        assertThat(v.outcome()).isEqualTo(DraftChecker.Outcome.UNCHECKED);
        assertThat(record.entries().get(0).read()).filteredOn(r -> r.text().startsWith("NOT IN"))
                .singleElement().satisfies(r -> assertThat(r.holds()).isFalse());
    }

    @Test
    void anAnswerWithoutAResultOrWithoutCitations_isSentBack() {
        var none = DraftChecker.parse("It looks fine to me.");
        assertThat(DraftChecker.objection(none, sources(null, null))).contains("no outcome");
        var bare = DraftChecker.parse("OUTCOME: DROP\nREASON: design.");
        assertThat(DraftChecker.objection(bare, sources(null, null))).contains("RESTS ON is empty");
    }
}
