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
        ProposeStep s = new ProposeStep(drafter, checker);
        ReflectionTestUtils.setField(s, "roadmap", roadmap.toString());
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

    @Test
    void eachDraftIsCheckedAndRecorded_andTheDigestIsKeptForTheReader(@TempDir Path dir) throws Exception {
        Path p = project(dir.resolve("p"));
        Path roadmap = Files.writeString(dir.resolve("roadmap.md"), "- [ ] **T1-AA: a thing** body\n");
        var d1 = new TicketDrafter.Draft("one", "o", "c", "T1", null, "dod", null);
        var d2 = new TicketDrafter.Draft("two", "o", "c", "T1", "T1-AA", "dod", null);
        when(drafter.draft(eq(List.of("T1-AA [open] a thing")), anyString()))
                .thenReturn(new TicketDrafter.Drafting(List.of(d1, d2), false, "{...}"));

        when(checker.checkAndRecord(anyString(), anyString(), any(), any(), any(DecisionRecord.class), anyString()))
                .thenReturn(new DraftChecker.Verdict(DraftChecker.Outcome.KEEP, "r", List.of(), List.of(), null, List.of(), null));

        var out = step(roadmap).propose(p);

        assertThat(out.drafts()).isEqualTo(2);
        verify(checker).checkAndRecord(eq("one"), anyString(), any(), any(), any(DecisionRecord.class), anyString());
        verify(checker).checkAndRecord(eq("two"), org.mockito.ArgumentMatchers.contains("\"existing_ticket\" : \"T1-AA\""),
                any(), any(), any(DecisionRecord.class), anyString());
        assertThat(Files.readString(p.resolve("meta/propose/digest.txt"))).startsWith("TICKET").contains("Build a counter.",
                "none recorded", "RUN: started 2026-11-21T10:00:00 {\"mode\": \"FRESH\"}", "last cycle result GOAL_FULFILLED at 10:05:00");
        assertThat(out.run()).contains("p unrecorded started 2026-11-21T10:00:00.000Z");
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
        verify(checker, never()).checkAndRecord(any(), any(), any(), any(), any(), any());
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
        assertThat(RoadmapIndex.of("- [x] **T4-AB: done thing** x\n- [~] **T2-C deferred one**\n"))
                .containsExactly("T4-AB [closed] done thing", "T2-C [deferred] deferred one");
    }
}
