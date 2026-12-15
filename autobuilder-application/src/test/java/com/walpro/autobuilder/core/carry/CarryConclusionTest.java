package com.walpro.autobuilder.core.carry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-FG rules 4-6: the evidence of the final tree decides; each missing condition is named; the outcome is traced. */
class CarryConclusionTest {

    private static final ObjectMapper M = new ObjectMapper();

    private static final String GOOD = """
            {"ticket": "T1-AA", "pinned": "0123456789abcdef", "run": "2026-11-23_10-00-00",
             "graded_tree": "the final tree of run 2026-11-23_10-00-00 (artifact-src.tar.gz), applied to the pinned commit",
             "run_terminal": "GOAL_FULFILLED", "run_yardstick_final_tree": "SMOKE: 3/3",
             "patch": {"path": "/a/carry.patch", "modified": ["src/main/java/x/Scan.java"],
                       "added": ["src/test/java/x/ScanTest.java"], "removed": [], "applies_to_pinned": true},
             "suite_pinned": {"exit": 0, "cases": 100, "pass": 98, "fail": 0, "skipped": 2},
             "suite_patched": {"exit": 0, "cases": 103, "pass": 101, "fail": 0, "skipped": 2},
             "regressions": [],
             "check": {"instrument": "test", "stated": "no match inside the cycle", "runnable_here": true,
                       "test_classes_added": ["x.ScanTest"], "cases": 3, "passed": 3, "failed": []}}
            """;

    private static JsonNode ev(String json) throws Exception {
        return M.readTree(json);
    }

    @Test
    void everyConditionHeld_closes_andTheNoteNamesTheTreeAndThatThePatchIsNotLanded() throws Exception {
        CarryConclusion.Outcome o = CarryConclusion.decide(ev(GOOD), "2026-11-23_09-00-00");
        assertThat(o.close()).isTrue();
        assertThat(o.note()).contains("CLOSED", "Graded: the final tree of run 2026-11-23_10-00-00", "Pinned commit `01234567`",
                "Regressions: none", "3 of 3 added case(s) pass (x.ScanTest)",
                "The patch is not applied to Autobuilder's sources; that is the operator's decision.");
    }

    @Test
    void aRegression_aFailingAddedCase_andAReplayCheck_eachLeaveItOpen_andAreNamed() throws Exception {
        assertThat(CarryConclusion.decide(ev(GOOD.replace("\"regressions\": []", "\"regressions\": [\"y.OldTest#works\"]")), "a").missing())
                .containsExactly("1 case(s) that pass at the pinned commit fail with the patch, first y.OldTest#works");
        assertThat(CarryConclusion.decide(ev(GOOD.replace("\"passed\": 3, \"failed\": []", "\"passed\": 2, \"failed\": [\"x.ScanTest#b\"]")), "a").missing())
                .containsExactly("1 of the added test case(s) fail");
        CarryConclusion.Outcome replay = CarryConclusion.decide(ev(GOOD.replace("\"instrument\": \"test\"", "\"instrument\": \"replay\"")
                .replace("\"runnable_here\": true", "\"runnable_here\": false")), "a");
        assertThat(replay.close()).isFalse();
        assertThat(replay.note()).contains("LEFT OPEN", "Not closed because: the stated check (replay) is not a test this step can run");
    }

    /** Attempt 2026-11-24_23-25-43 rewrote an existing test the copy did not contain; the existing tests are the operator's. */
    @Test
    void aPatchThatChangesOrRemovesAnExistingTest_leavesItOpen() throws Exception {
        String changed = GOOD.replace("\"modified\": [\"src/main/java/x/Scan.java\"]",
                "\"modified\": [\"src/main/java/x/Scan.java\", \"src/test/java/x/ScanIT.java\"]");
        assertThat(CarryConclusion.decide(ev(changed), "a").missing())
                .anyMatch(m -> m.contains("changes or removes 1 existing test file(s), first src/test/java/x/ScanIT.java"));
        String removed = GOOD.replace("\"removed\": []", "\"removed\": [\"src/test/java/x/OldTest.java\"]");
        assertThat(CarryConclusion.decide(ev(removed), "a").close()).isFalse();
        assertThat(CarryConclusion.decide(ev(GOOD), "a").close()).as("an ADDED test is the loop's").isTrue();
    }

    @Test
    void noChange_orAPatchThatDoesNotApply_orAFailingSuite_leaveItOpen() throws Exception {
        String none = GOOD.replace("\"modified\": [\"src/main/java/x/Scan.java\"]", "\"modified\": []")
                .replace("\"added\": [\"src/test/java/x/ScanTest.java\"]", "\"added\": []");
        assertThat(CarryConclusion.decide(ev(none), "a").missing()).contains("the run changed nothing under src/");
        assertThat(CarryConclusion.decide(ev(GOOD.replace("\"applies_to_pinned\": true", "\"applies_to_pinned\": false")), "a").missing())
                .containsExactly("the patch does not apply to the pinned commit");
        assertThat(CarryConclusion.decide(ev(GOOD.replace("\"cases\": 103, \"pass\": 101, \"fail\": 0", "\"cases\": 103, \"pass\": 100, \"fail\": 1")), "a").missing())
                .singleElement().asString().startsWith("the full suite does not pass with the patch");
    }

    @Test
    void theOutcomeIsAppendedToTheTicketAndRecordedAfterItsSelection(@TempDir Path repo) throws Exception {
        Path roadmap = repo.resolve(".claude-memory/roadmap.md");
        Files.createDirectories(roadmap.getParent());
        Files.writeString(roadmap, "# R\n\n## Tier 1 — Correctness\n\n- [~] **T1-AA: a scan** -- **filed**\n  - **DoD:** a test.\n");
        Files.writeString(repo.resolve(".claude-memory/roadmap-overview.md"), "- [~] `T1-AA` -- a scan\n");
        Path attempt = repo.resolve("attempt");
        Files.createDirectories(attempt);
        Files.writeString(attempt.resolve("selection.json"),
                "{\"ticket\": \"T1-AA\", \"rule\": \"T4-ZZ\", \"attempt\": \"2026-11-23_09-00-00\", \"decision\": \"T1-AA#1\"}");
        Files.writeString(attempt.resolve("evidence.json"), GOOD);

        String id = CarryConclusion.conclude(repo, roadmap, attempt);

        assertThat(id).isEqualTo("T1-AA#1");
        assertThat(Files.readString(roadmap)).startsWith("# R").contains("- [x] **T1-AA: a scan**", "carry-through attempt 2026-11-23_09-00-00 -- CLOSED");
        assertThat(Files.readString(repo.resolve(".claude-memory/roadmap-overview.md"))).startsWith("- [x] `T1-AA`");
        DecisionRecord.Entry e = DecisionRecord.besideRoadmap(roadmap).entries().get(0);
        assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CLOSED);
        assertThat(e.follows()).isEqualTo("T1-AA#1");
        assertThat(e.run().archive()).isEqualTo("2026-11-23_10-00-00");
    }
}
