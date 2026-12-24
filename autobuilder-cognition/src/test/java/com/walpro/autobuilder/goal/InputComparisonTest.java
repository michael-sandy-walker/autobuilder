package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.InputComparisonCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ChatResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-EC slice 5: the answers read as the local model really gave them in the offline replay. */
class InputComparisonTest {

    private static InputComparison comparing(LLMClient llm) {
        return new InputComparison(new BuiltInInputComparison(llm), CapabilityRunner.unrecorded());
    }

    private static InputComparison answering(String answer) {
        LLMClient llm = mock(LLMClient.class);
        ChatResponse body = mock(ChatResponse.class);
        when(body.getFirstContent()).thenReturn(answer);
        when(llm.ask(any(), any())).thenReturn(ResponseEntity.ok(body));
        return comparing(llm);
    }

    private static final InputComparison.Difference D = new InputComparison.Difference("the title limit", "120", "200");

    @Test
    void sameConceptTakesTheTypeNameFromAPath_andNoneIsNothing() {
        assertThat(answering("SAME: service/LoanService").sameConcept("s", List.of(), "x")).containsExactly("LoanService");
        assertThat(answering("SAME: Book\nSAME: Book").sameConcept("s", List.of(), "x")).containsExactly("Book");
        assertThat(answering("NONE").sameConcept("s", List.of(), "x")).isEmpty();
        assertThat(answering("SAME: NONE").sameConcept("s", List.of(), "x")).isEmpty();
    }

    /** field128: at the run's effort each of these came back short, and each answer was a whole list. */
    @Test
    void theListQuestionsAskAtTheirOwnEffort_andTheOthersAtTheRuns() {
        LLMClient llm = mock(LLMClient.class);
        InputComparison comparison = comparing(llm);

        comparison.typesToUse("kit", "i", List.of("Isbn"));
        comparison.stating(List.of("a line"), D);
        verify(llm, times(2)).ask(any(), eq("low"));

        comparison.settledByIntent("i", D);
        verify(llm).ask(any(), isNull());
    }

    /** T1-GQ, T1-GR: the lines a decision rules out -- asked of either side by name, at the list effort; none asked of none. */
    @Test
    @SuppressWarnings("unchecked")
    void contradictingReadsTheNumbers_namesTheSide_atTheListEffort_andAsksNothingOfNoLines() {
        List<String> lines = List.of("The application has a menu.", "Flowers have random colors.",
                "The menu includes an option to specify a username.");
        assertThat(answering("LINES: 1, 3").contradicting(InputComparison.BROUGHT, lines, "Control menu availability", "Remove the menu bar"))
                .containsExactly(lines.get(0), lines.get(2));
        assertThat(answering("NONE").contradicting(InputComparison.RECEIVING, lines, "s", "d")).isEmpty();

        LLMClient llm = mock(LLMClient.class);
        org.mockito.ArgumentCaptor<List<Message>> sent = org.mockito.ArgumentCaptor.forClass(List.class);
        comparing(llm).contradicting(InputComparison.RECEIVING, List.of("a line"), "s", "d");
        verify(llm).ask(sent.capture(), eq("low"));
        assertThat(sent.getValue().get(1).getContent()).startsWith("THE RECEIVING PROJECT'S REQUIREMENTS:");
        comparing(llm).contradicting(InputComparison.BROUGHT, List.of(), "s", "d");
        verify(llm, times(1)).ask(any(), any());
    }

    /** field128's real answer: every line stating the rule, not only the obligation's. */
    @Test
    void statingTakesEveryLineNumbered() {
        List<String> lines = List.of("title at most 120", "title required", "400 when title exceeds 120");
        assertThat(answering("1, 3").stating(lines, D)).containsExactly(lines.get(0), lines.get(2));
    }

    /** The replay's real answers came bare, without the prefix. */
    @Test
    void typesToUseTakesOnlyNamesOnTheList() {
        List<String> types = List.of("Isbn", "CatalogueEntry", "LendingPolicy");
        assertThat(answering("Isbn, LendingPolicy").typesToUse("kit", "i", types)).containsExactly("Isbn", "LendingPolicy");
        assertThat(answering("TYPES: Isbn").typesToUse("kit", "i", types)).containsExactly("Isbn");
        assertThat(answering("NONE").typesToUse("kit", "i", types)).isEmpty();
        assertThat(answering("Invented").typesToUse("kit", "i", types)).isEmpty();
        assertThat(answering("").typesToUse("kit", "i", types)).isEmpty();
    }

    @Test
    void differencesAreReadLineByLine_andNoneIsNone() {
        var out = answering("""
                DIFFERENCE: maximum title length | RECEIVING: title must be at most 120 characters | OTHER: title must be at most 200 characters
                DIFFERENCE: ISBN check-digit validation | RECEIVING: ISBN need only be 13 digits | OTHER: the 13th digit must be the check digit
                """).differences("s", "a", "b");
        assertThat(out).hasSize(2);
        assertThat(out.get(0).what()).isEqualTo("maximum title length");
        assertThat(out.get(0).other()).isEqualTo("title must be at most 200 characters");
        assertThat(answering("NONE").differences("s", "a", "b")).isEmpty();
    }

    @Test
    void anUnusableAnswerAnswersNothing() {
        InputComparison c = answering("");
        assertThat(c.sameConcept("s", List.of(), "x")).isEmpty();
        assertThat(c.differences("s", "a", "b")).isEmpty();
        assertThat(c.settledByIntent("i", D)).isFalse();
        assertThat(c.contradicts("s", "i", "c")).isFalse();
        assertThat(c.stating(List.of("a"), D)).isEmpty();
    }

    @Test
    void settledAndContradictsAreReadFromTheirVerdicts() {
        assertThat(answering("SETTLED").settledByIntent("i", D)).isTrue();
        assertThat(answering("OPEN").settledByIntent("i", D)).isFalse();
        assertThat(answering("VERDICT: CONTRADICTS\nREASON: it serves HTTP").contradicts("s", "i", "c")).isTrue();
        assertThat(answering("VERDICT: APPLIES\nREASON: it is about the parser").contradicts("s", "i", "c")).isFalse();
    }

    @Test
    void statingReadsTheNumbersItWasGiven_andIgnoresOthers() {
        List<String> lines = List.of("one", "two", "three");
        assertThat(answering("LINES: 2").stating(lines, D)).containsExactly("two");
        assertThat(answering("4").stating(lines, D)).isEmpty();
        assertThat(answering("LINES: 1, 3").stating(lines, D)).containsExactly("one", "three");
        assertThat(answering("NONE").stating(lines, D)).isEmpty();
    }

    /** T4-ED: the options read one per line, each a resolution and what it changes; at most four; none is none. */
    @Test
    void theOptionsAreReadAsResolutionAndEffect() {
        String answer = "Here are the options:\nOPTION: Keep 120 characters | EFFECT: imported titles over 120 are refused\n"
                + "OPTION: Take 200 characters | EFFECT: longer titles everywhere\nnoise\n"
                + "OPTION: 200 for imports, 120 for new books | EFFECT: two limits to keep apart\n"
                + "OPTION: a | EFFECT: b\nOPTION: c | EFFECT: d\n";

        List<InputComparison.Option> options = answering(answer).options("s", "i", "a rule", "the title limit", "120", "200");

        assertThat(options).hasSize(4);
        assertThat(options.get(2)).isEqualTo(new InputComparison.Option("200 for imports, 120 for new books", "two limits to keep apart"));
        assertThat(answering("I cannot tell.").options("s", "i", "a rule", "x", "y", "z")).isEmpty();
    }

    /** T1-GX: for a file both projects have, each option says whose file the merge starts from, as a field of its own. */
    @Test
    void aFilesOptionsCarryTheirBase_andOtherOptionsNone() {
        String answer = "OPTION: Keep ours, add their dependencies | EFFECT: our name and start class stay | BASE: RECEIVING\n"
                + "OPTION: Take theirs | EFFECT: their start class | BASE: brought | RECOMMENDED\n"
                + "OPTION: Write a new one from both | EFFECT: both kinds of window | BASE: NONE\n"
                + "WHY: it is what the import was for.\n";

        List<InputComparison.Option> file = answering(answer).options("s", "i", "a file", "app/pom.xml", "y", "z", true);

        assertThat(file).extracting(InputComparison.Option::base).containsExactly("receiving", "input", null);
        assertThat(file.get(0).effect()).isEqualTo("our name and start class stay");
        assertThat(file.get(1).recommended()).isTrue();
        assertThat(answering(answer).options("s", "i", "a rule", "x", "y", "z")).extracting(InputComparison.Option::base)
                .as("a rule's options have no base").containsOnlyNulls();
    }

    @Test
    void oneOptionIsRecommended_withItsReason_andASecondMarkDoesNotCount() {
        String answer = "OPTION: Keep 120 | EFFECT: longer imports refused\n"
                + "OPTION: 200 for imports, 120 for new books | EFFECT: two limits | RECOMMENDED\n"
                + "OPTION: Take 200 | EFFECT: longer titles | RECOMMENDED\n"
                + "WHY: the import is what the project was extended for.\n";

        List<InputComparison.Option> options = answering(answer).options("s", "i", "a rule", "x", "y", "z");

        assertThat(options).extracting(InputComparison.Option::recommended).containsExactly(false, true, false);
        assertThat(options.get(1).why()).isEqualTo("the import is what the project was extended for.");
        assertThat(options.get(0).why()).isNull();
        assertThat(answering("OPTION: a | EFFECT: b\n").options("s", "i", "k", "x", "y", "z").get(0).recommended()).isFalse();
    }

    /** Field: the mark at a line's end came back as "| RECOMMENDED." or on the WHY line; the number line does not. */
    @Test
    void theRecommendationIsReadFromItsNumber_orAnInlineMarkWithPunctuation() {
        String numbered = "OPTION: Keep 120 | EFFECT: a\nOPTION: Take 200 | EFFECT: b\nOPTION: Both | EFFECT: c\n"
                + "RECOMMENDED: 3\nWHY: imports need the longer limit.\n";
        assertThat(answering(numbered).options("s", "i", "k", "x", "y", "z"))
                .extracting(InputComparison.Option::recommended).containsExactly(false, false, true);

        String punctuated = "OPTION: Keep 120 | EFFECT: a | RECOMMENDED.\nOPTION: Take 200 | EFFECT: b\nWHY: it is the seed's rule.\n";
        List<InputComparison.Option> options = answering(punctuated).options("s", "i", "k", "x", "y", "z");
        assertThat(options.get(0).recommended()).isTrue();
        assertThat(options.get(0).effect()).isEqualTo("a");
        assertThat(options.get(0).why()).isEqualTo("it is the seed's rule.");
    }

    @Test
    void optionsWithoutAUsableMark_askOnceWhichOneIsRecommended() {
        LLMClient llm = mock(LLMClient.class);
        ChatResponse first = mock(ChatResponse.class);
        when(first.getFirstContent()).thenReturn("OPTION: Keep 120 | EFFECT: a\nOPTION: Take 200 | EFFECT: b\n"
                + "WHY: imports need it. | RECOMMENDED\n");
        ChatResponse second = mock(ChatResponse.class);
        when(second.getFirstContent()).thenReturn("RECOMMENDED: 2\nWHY: imports need the longer limit.");
        when(llm.ask(any(), any())).thenReturn(ResponseEntity.ok(first), ResponseEntity.ok(second));

        List<InputComparison.Option> options = comparing(llm).options("s", "i", "k", "x", "y", "z");

        assertThat(options).extracting(InputComparison.Option::recommended).containsExactly(false, true);
        assertThat(options.get(1).why()).isEqualTo("imports need the longer limit.");
        verify(llm, times(2)).ask(any(), any());
    }

    /** T4-EY: a pair's verdict and reason are read; an answer without a verdict is UNKNOWN, never TOGETHER. */
    @Test
    void togetherReadsItsThreeVerdicts_andAnUnreadableAnswerIsUnknown() {
        var c = answering("VERDICT: CONTRADICTS\nREASON: pausing needs the menu bar that the other decision removes");
        assertThat(c.together("s", "a", "b").verdict()).isEqualTo(InputComparison.Together.CONTRADICTS);
        assertThat(c.together("s", "a", "b").reason()).isEqualTo("pausing needs the menu bar that the other decision removes");
        assertThat(answering("VERDICT: TENSION\nREASON: a popup menu").together("s", "a", "b").verdict())
                .isEqualTo(InputComparison.Together.TENSION);
        assertThat(answering("VERDICT: TOGETHER\nREASON: unrelated").together("s", "a", "b").verdict())
                .isEqualTo(InputComparison.Together.TOGETHER);
        assertThat(answering("I think they are fine.").together("s", "a", "b").verdict())
                .isEqualTo(InputComparison.Together.UNKNOWN);
        assertThat(answering("").together("s", "a", "b").verdict()).isEqualTo(InputComparison.Together.UNKNOWN);
    }

    /** T4-EY: the screening names pairs as i-j; NONE is nothing to ask, an unreadable answer is null (could not narrow). */
    @Test
    void screeningReadsPairsInEitherOrder_NoneIsEmpty_andAnUnreadableAnswerIsNull() {
        List<String> three = List.of("a", "b", "c");
        assertThat(answering("PAIRS: 3-1, 2-3, 1-3, 4-1, 2-2").screen("s", three))
                .extracting(p -> p[0] + "-" + p[1]).containsExactly("1-3", "2-3");
        assertThat(answering("PAIRS: NONE").screen("s", three)).isEmpty();
        assertThat(answering("").screen("s", three)).isNull();
        assertThat(answering("They all fit.").screen("s", three)).isNull();
        assertThat(answering("PAIRS: 1-2").screen("s", List.of("only one"))).isEmpty();
    }

    /** T4-ME: another comparison's answers count as given; one to another question, or a withdrawn one, settles nothing. */
    @Test
    void anotherComparisonsAnswersCount_andOneThatDoesNotFitSettlesNothing() {
        var other = mock(InputComparisonCapability.class);
        when(other.descriptor()).thenReturn(new BuiltInInputComparison(mock(LLMClient.class)).descriptor());
        when(other.execute(any(), any())).thenAnswer(call -> new CapabilityResult.Success<InputComparisonCapability.Answer>(
                switch (call.<InputComparisonCapability.Request>getArgument(0)) {
                    case InputComparisonCapability.Stating q -> new InputComparisonCapability.Lines(List.of(2, 7, 2));
                    case InputComparisonCapability.PairsToAsk q -> new InputComparisonCapability.Pairs(
                            List.of(new InputComparisonCapability.Pair(2, 1), new InputComparisonCapability.Pair(1, 9)));
                    case InputComparisonCapability.TypesToUse q -> new InputComparisonCapability.Names(List.of("Isbn", "Invented"));
                    default -> new InputComparisonCapability.Decided(true);
                }, List.of(), Map.of()));
        var c = new InputComparison(other, CapabilityRunner.unrecorded());
        assertThat(c.stating(List.of("one", "two"), D)).containsExactly("two");
        assertThat(c.screen("s", List.of("a", "b"))).extracting(p -> p[0] + "-" + p[1]).containsExactly("1-2");
        assertThat(c.typesToUse("kit", "i", List.of("Isbn"))).containsExactly("Isbn");
        assertThat(c.contradicts("s", "i", "c")).isTrue();
        assertThat(c.differences("s", "a", "b")).as("a yes is no list of differences").isEmpty();

        var withdrawn = new InputComparison(other, new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope,
                                                  java.util.function.Predicate<O> usable) {
                throw new AssertionError("an input's questions are no attempts");
            }

            @Override
            public java.util.Optional<String> withheld(Capability<?, ?> capability) {
                return java.util.Optional.of("input-comparison is REVOKED");
            }
        });
        assertThat(withdrawn.contradicts("s", "i", "c")).isFalse();
        assertThat(withdrawn.screen("s", List.of("a", "b"))).as("could not narrow").isNull();
    }
}
