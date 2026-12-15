package com.walpro.autobuilder.core.stuck;

import com.walpro.autobuilder.build.TestRunGate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.StuckObservation;
/**
 * T6-T: a set of failing tests is followed as it changes. Ladder-grind, four runs (2026-10-10/11): each took one
 * trace, always of the same test, while two to four kept failing; and a trace stayed in the prompt after its test
 * had begun to pass.
 */
class StuckLayerFailingTestsTest {

    private static final List<String> EVIDENCE = List.of(
            "LedgerTest.totals -- expected 3 but was 2",
            "QuillTest.dries -- expected true",
            "WellTest.fills -- expected 9");
    private static final Map<String, String> TREE = Map.of("src/main/java/org/sample/Quill.java", "class Quill {}");
    private static final Map<String, String> LATER_TREE = Map.of("src/main/java/org/sample/Quill.java", "class Quill { int nib; }");

    private static StuckLayer layerWhereFail(String... names) {
        StuckLayer layer = new StuckLayer();
        TestRunGate gate = mock(TestRunGate.class);
        when(gate.treeFailing()).thenReturn(Optional.of(Set.of(names)));
        ReflectionTestUtils.setField(layer, "testRunGate", gate);
        return layer;
    }

    private static void traced(StuckLayer layer, String test, Map<String, String> tree, long at) {
        @SuppressWarnings("unchecked")
        Map<String, Integer> on = (Map<String, Integer>) ReflectionTestUtils.getField(layer, "tracedOnTree");
        @SuppressWarnings("unchecked")
        Map<String, Long> when = (Map<String, Long>) ReflectionTestUtils.getField(layer, "tracedAt");
        on.put(test, tree.hashCode());
        when.put(test, at);
    }

    private static String name(Optional<StuckLayer.FailingTest> t) {
        return t.map(f -> f.testClass() + "." + f.method()).orElse(null);
    }

    @Test
    void theTraceGoesToATestNotTracedYetAndSkipsOneThatPassesNow() {
        StuckLayer layer = layerWhereFail("LedgerTest.totals", "WellTest.fills");   // QuillTest.dries passes now

        assertThat(name(layer.nextToTrace(EVIDENCE, TREE))).isEqualTo("LedgerTest.totals");
        traced(layer, "LedgerTest.totals", TREE, 1);
        assertThat(name(layer.nextToTrace(EVIDENCE, TREE))).as("the next one, not the first again").isEqualTo("WellTest.fills");
        traced(layer, "WellTest.fills", TREE, 2);
        assertThat(layer.nextToTrace(EVIDENCE, TREE)).as("each traced on this very tree: nothing new to say").isEmpty();
    }

    @Test
    void whenEachWasTracedTheOneWhoseTraceIsOfAnOlderTreeAndOldestIsTakenAgain() {
        StuckLayer layer = layerWhereFail("LedgerTest.totals", "QuillTest.dries", "WellTest.fills");
        traced(layer, "LedgerTest.totals", TREE, 2);
        traced(layer, "QuillTest.dries", TREE, 1);
        traced(layer, "WellTest.fills", LATER_TREE, 3);

        assertThat(name(layer.nextToTrace(EVIDENCE, LATER_TREE))).isEqualTo("QuillTest.dries");
    }

    @Test
    void aTraceIsShownOnlyWhileItsTestStillFails() {
        StuckLedger ledger = new StuckLedger();
        StuckObservation o = new StuckObservation(StuckObservation.Source.TEST_FAILURES,
                "the same tests keep failing: LedgerTest.totals, QuillTest.dries", "sg", "c1", EVIDENCE);
        ledger.observe(o);
        StuckLedger.Entry e = ledger.pending().get(0);
        String ledgerTrace = "The failing test LedgerTest.totals was run again under the debugger. It failed with: 2";
        String quillTrace = "The failing test QuillTest.dries was run again under the debugger. It failed with: false";
        ledger.recordAsked(e, new StuckDiagnosis.Asked("q", "observation", ledgerTrace, false), "c1", "sg");
        ledger.observe(new StuckObservation(o.source(), o.signature(), "sg", "c2", EVIDENCE));
        ledger.recordAsked(e, new StuckDiagnosis.Asked("q", "observation", quillTrace, false), "c2", "sg");

        assertThat(StuckLayer.shownAnswer(e, Optional.of(Set.of("LedgerTest.totals", "QuillTest.dries"))))
                .as("both still fail: both traces, the latest first").isEqualTo(quillTrace + "\n" + ledgerTrace);
        assertThat(StuckLayer.shownAnswer(e, Optional.of(Set.of("QuillTest.dries")))).isEqualTo(quillTrace);
        assertThat(StuckLayer.shownAnswer(e, Optional.of(Set.of("WellTest.fills"))))
                .as("every test it traced passes now").isNull();
        assertThat(StuckLayer.shownAnswer(e, Optional.empty())).as("the tree's tests unknown: nothing is withheld")
                .contains(ledgerTrace).contains(quillTrace);
    }

    /**
     * T6-T, the user's "a register of corrected method names" (2026-10-13): what the run already wrote, was
     * corrected on and stopped writing is said in the prompt before it is written again -- one line each, and only
     * while there is room.
     */
    @Test
    void whatWasPutRightEarlierInTheRunIsNamedBeforeItIsWrittenAgain() {
        StuckLayer layer = new StuckLayer();
        StuckLedger ledger = layer.ledger();
        for (String c : List.of("c1", "c2", "c3")) {
            ledger.observe(new StuckObservation(StuckObservation.Source.BUILD, "the build fails: Quill has no getInk()", "sg", c, List.of()));
        }
        Map<String, String> tree = Map.of("src/main/java/org/sample/Quill.java",
                "package org.sample;\npublic class Quill { public String ink() { return \"black\"; } }\n");
        var types = com.walpro.autobuilder.build.StuckQuestions.TypeAuthority.platform();
        assertThat(layer.correctedBlock(10_000, tree, types)).as("still failing: nothing is corrected yet").isNull();
        ledger.recordAsked(ledger.pending().get(0), new StuckDiagnosis.Asked("q", "structure", "Quill declares: ink().", false), "c3", "sg");
        ledger.buildSucceeded("c4");

        assertThat(layer.correctedBlock(10_000, tree, types)).contains("CORRECTED EARLIER IN THIS RUN", "  - Quill has no getInk()")
                .doesNotContain("the build fails:");
        assertThat(layer.correctedBlock(5, tree, types)).as("no room for a line: nothing, never a heading alone").isNull();
    }

    /**
     * Field68 run 1 (2026-10-13): a failure "X has no m()" was put right by ADDING m to X, which the work asked
     * for -- and the register went on saying "do not write it again" of a method the code needs and has. Whether a
     * type declares a member is asked of the tree each time; the register only remembers that it was once asked.
     */
    @Test
    void aMemberThatWasPutRightByDeclaringItIsNoLongerNamed() {
        StuckLayer layer = new StuckLayer();
        StuckLedger ledger = layer.ledger();
        for (String c : List.of("c1", "c2", "c3")) {
            ledger.observe(new StuckObservation(StuckObservation.Source.BUILD, "the build fails: Quill has no getInk()", "sg", c, List.of()));
        }
        ledger.recordAsked(ledger.pending().get(0), new StuckDiagnosis.Asked("q", "structure", "Quill declares: ink().", false), "c3", "sg");
        ledger.buildSucceeded("c4");
        Map<String, String> withIt = Map.of("src/main/java/org/sample/Quill.java",
                "package org.sample;\npublic class Quill { public String getInk() { return \"black\"; } }\n");

        assertThat(layer.correctedBlock(10_000, withIt, com.walpro.autobuilder.build.StuckQuestions.TypeAuthority.platform()))
                .isNull();
    }

    /**
     * T6-T, ladder-rows 2026-10-16_04-11-22: the files a failing trace ran through were shown in the prompt, and the
     * test's setup objects came along with the class the fault was in. Of a trace whose answer was decided by a
     * method answering nothing, only that method's types count -- with every method the trace ran in them.
     */
    @Test
    void theFailingPathIsTheTypesOfTheMethodsWhoseEmptyAnswerDecidedIt_withEveryMethodTheTraceRanInThem() {
        StuckLayer layer = layerWhereFail("GateTest.carriesTheRow", "RowsTest.reads");
        layer.recordTrace("GateTest.carriesTheRow", List.of(
                new ExecutionTrace.Call(1, "org.ink.Runner", "isEnabled", List.of(), "false", false, 3, List.of()),
                new ExecutionTrace.Call(0, "org.ink.Runner", "<init>", List.of(), "void", false, 2, List.of()),
                new ExecutionTrace.Call(2, "org.ink.Outcome", "result", List.of(), "\"FAILED\"", false, 5, List.of()),
                new ExecutionTrace.Call(2, "org.ink.Reports", "read", List.of(), "Optional(Optional.empty)", false, 40, List.of()),
                new ExecutionTrace.Call(2, "org.ink.Gate$Lines", "failureLines", List.of(), "ArrayList([\"x\"])", false, 70, List.of()),
                new ExecutionTrace.Call(1, "org.ink.Gate", "fresh", List.of(), "Optional(Optional.empty)", false, 30, List.of()),
                new ExecutionTrace.Call(0, "org.ink.Gate", "verify", List.of(), "\"blocked\"", false, 20, List.of())));
        // a failure no method answered nothing in: every type its trace ran through, as before
        layer.recordTrace("RowsTest.reads", List.of(
                new ExecutionTrace.Call(0, "org.ink.Rows", "of", List.of(), "\"one\"", false, 9, List.of())));

        assertThat(layer.failingPath()).containsOnlyKeys("Reports", "Gate", "Rows");
        assertThat(layer.failingPath().get("Gate")).containsExactly("failureLines", "fresh", "verify");
        assertThat(layer.methodsOnFailingPath("Runner")).as("the edits block still names every traced method")
                .containsExactly("isEnabled");
    }
}
