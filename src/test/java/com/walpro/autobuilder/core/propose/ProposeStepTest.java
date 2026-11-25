package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-FC: one run's proposal -- every draft checked and recorded once, "nothing to file" recorded, no answer not. */
class ProposeStepTest {

    private final TicketDrafter drafter = mock(TicketDrafter.class);
    private final DraftChecker checker = mock(DraftChecker.class);

    private ProposeStep step(Path roadmap) {
        ProposeStep s = new ProposeStep(drafter, checker, null);
        ReflectionTestUtils.setField(s, "roadmap", roadmap.toString());
        ReflectionTestUtils.setField(s, "act", false);   // acting on drafts: TicketActionsTest
        return s;
    }

    private static Path project(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("logs"));
        Files.createDirectories(dir.resolve("bootstrap"));
        Files.writeString(dir.resolve("bootstrap/seed.txt"), "Build a counter.");
        Files.writeString(dir.resolve("logs/behaviour.ndjson"), """
                {
                  "timestamp" : "2026-11-21T10:00:00.000Z",
                  "event" : "run_started",
                  "payload" : { "mode" : "FRESH" }
                }
                {"timestamp":"2026-11-21T10:05:00.000Z","event":"cycle_end","payload":{"resultState":"GOAL_FULFILLED"}}
                """);
        return dir;
    }

    /**
     * T6-X: the Observatory follows a review at once; a review of one of Autobuilder's own roadmap decisions belongs to
     * no project, so the follow runs with none (ProposeCommand "-" --follow-reviews) and still finds it.
     */
    @Test
    void reviewsOfTheRoadmapsOwnDecisionsAreFollowedWithNoProject(@TempDir Path dir) throws Exception {
        Path roadmap = Files.writeString(dir.resolve("roadmap.md"), "## Tier 4\n- [ ] **T4-AA: a thing** body\n");
        DecisionRecord own = DecisionRecord.besideRoadmap(roadmap);
        var created = own.append(null, DecisionRecord.Kind.TICKET_CREATED, "T4-AA", List.of("T4-AA"),
                "created T4-AA", "from a draft", List.of(), null, null);
        Files.writeString(dir.resolve("decision-reviews.ndjson"), "{\"decision\": \"" + created.id()
                + "\", \"assessment\": \"QUESTION\", \"reason\": \"which run?\", \"reviewer\": \"operator\","
                + " \"at\": \"2026-11-25T12:00:00Z\"}\n");
        ProposeStep s = step(roadmap);
        ReflectionTestUtils.setField(s, "act", true);

        assertThat(s.followReviews(null)).isEqualTo(1);
        assertThat(Files.readString(roadmap)).contains("which run?");
        assertThat(s.followReviews(null)).isZero();
    }

    @Test
    void eachDraftIsCheckedAndRecorded_andTheDigestIsKeptForTheReader(@TempDir Path dir) throws Exception {
        Path p = project(dir.resolve("p"));
        Path roadmap = Files.writeString(dir.resolve("roadmap.md"), "- [ ] **T1-AA: a thing** body\n");
        var d1 = new TicketDrafter.Draft("one", "o", "c", "T1", null, "dod", null);
        var d2 = new TicketDrafter.Draft("two", "o", "c", "T1", "T1-AA", "dod", null);
        when(drafter.draft(eq(List.of("T1-AA [open] a thing")), anyString()))
                .thenReturn(new TicketDrafter.Drafting(List.of(d1, d2), false, "{...}"));

        when(checker.checkAndRecord(anyString(), anyList(), anyString(), anyString(), any(), any(), any(DecisionRecord.class), any()))
                .thenReturn(new DraftChecker.Checked(new DraftChecker.Result(DraftChecker.Outcome.KEEP, "r", List.of(), List.of(), null, List.of(), null), null));

        var out = step(roadmap).propose(p);

        assertThat(out.drafts()).isEqualTo(2);
        verify(checker).checkAndRecord(eq("one"), eq(List.of()), anyString(), anyString(), any(), any(), any(DecisionRecord.class), any());
        verify(checker).checkAndRecord(eq("two"), eq(List.of("T1-AA")), org.mockito.ArgumentMatchers.contains("\"existing_ticket\" : \"T1-AA\""),
                anyString(), any(), any(), any(DecisionRecord.class), any());
        assertThat(Files.readString(p.resolve("meta/propose/digest.txt"))).startsWith("TICKET").contains("Build a counter.",
                "none recorded", "RUN: started 2026-11-21T10:00:00 {\"mode\": \"FRESH\"}", "last cycle result GOAL_FULFILLED at 10:05:00");
        assertThat(out.run()).isEqualTo("p started 2026-11-21T10:00:00.000Z");
    }

    /** Field 2026-11-21: the step's own prompts land in the same log; the checker must see the run as it ended. */
    @Test
    @SuppressWarnings("unchecked")
    void theCheckerReadsTheLogsAsTheRunLeftThem_notWhatTheStepItselfLogged(@TempDir Path dir) throws Exception {
        Path p = project(dir.resolve("p"));
        Path log = Files.writeString(p.resolve("logs/autobuilder.log"), "the run's last line\n");
        var d = new TicketDrafter.Draft("one", "o", "c", "T1", null, "dod", null);
        when(drafter.draft(anyList(), anyString())).thenAnswer(inv -> {
            Files.writeString(log, "[USR] the drafter's prompt with the draft's own words\n",
                    java.nio.file.StandardOpenOption.APPEND);
            return new TicketDrafter.Drafting(List.of(d), false, "{}");
        });
        var seen = org.mockito.ArgumentCaptor.forClass(DraftChecker.Sources.class);
        when(checker.checkAndRecord(anyString(), anyList(), anyString(), anyString(), seen.capture(), any(), any(DecisionRecord.class), any()))
                .thenReturn(new DraftChecker.Checked(new DraftChecker.Result(DraftChecker.Outcome.KEEP, "r", List.of(), List.of(), null, List.of(), null), null));

        step(dir.resolve("none.md")).propose(p);

        assertThat(seen.getValue().sources().get("autobuilder.log")).containsExactly("the run's last line");
    }

    @Test
    void nothingToFileIsADecisionToo(@TempDir Path dir) throws Exception {
        Path p = project(dir.resolve("p"));
        when(drafter.draft(anyList(), anyString())).thenReturn(new TicketDrafter.Drafting(List.of(), true, "{}"));

        step(dir.resolve("none.md")).propose(p);

        assertThat(new DecisionRecord(p).entries()).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.NOTHING_TO_FILE);
            assertThat(e.why()).contains("found nothing");
        });
        verify(checker, never()).checkAndRecord(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void noUsableAnswerRecordsNothing(@TempDir Path dir) throws Exception {
        Path p = project(dir.resolve("p"));
        when(drafter.draft(anyList(), anyString())).thenReturn(new TicketDrafter.Drafting(null, false, "garbled"));

        var out = step(dir.resolve("none.md")).propose(p);

        assertThat(out.note()).contains("no usable answer");
        assertThat(new DecisionRecord(p).entries()).isEmpty();
        assertThat(Files.readString(p.resolve("meta/propose/drafter-answer.txt"))).isEqualTo("garbled");
    }

    @Test
    void atRunEndDoesNothingWhenSwitchedOff(@TempDir Path dir) throws Exception {
        ProposeStep s = step(dir.resolve("none.md"));
        ReflectionTestUtils.setField(s, "atRunEnd", false);
        ReflectionTestUtils.setField(s, "basePath", project(dir.resolve("p")).toString());
        s.atRunEnd();
        assertThat(s.running()).isFalse();
        verify(drafter, never()).draft(anyList(), anyString());
    }

    @Test
    void theDraftersAnswerIsReadLikeTheScriptReadIt() {
        var d = TicketDrafter.parse("Here:\n```json\n{\"drafts\": [{\"title\": \"t\", \"observed\": \"o\", "
                + "\"suspected_cause\": \"c\", \"existing_ticket\": null}], \"nothing_to_file\": false}\n```");
        assertThat(d.answered()).isTrue();
        assertThat(d.drafts()).singleElement().satisfies(x -> {
            assertThat(x.title()).isEqualTo("t");
            assertThat(x.existingTicket()).isNull();
        });
        assertThat(TicketDrafter.parse("no json here").answered()).isFalse();
        assertThat(RoadmapIndex.of("- [x] **T4-AB: done thing** x\n- [~] **T2-C going on**\n- [>] **T3-D: set aside**\n"))
                .containsExactly("T4-AB [closed] done thing", "T2-C [in progress] going on", "T3-D [deferred] set aside");
    }
}
