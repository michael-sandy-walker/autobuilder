package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;
import com.walpro.autobuilder.core.roadmap.RoadmapWriterTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-EZ: Autobuilder creates, changes and retracts its roadmap tickets -- on what the checker kept, and on what the
 * review (a Claude session or the operator) says afterwards. Every write leaves one entry in its own record.
 */
class TicketActionsTest {

    private static final DecisionRecord.Run RUN =
            new DecisionRecord.Run("firestarter", "lineage-1", "2026-11-22T01:10:00.000+01:00", "2026-11-22_01-09-00", null);

    private Path roadmap;
    private DecisionRecord project;
    private DecisionRecord own;
    private TicketActions actions;

    private void setUp(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("memory"));
        roadmap = RoadmapWriterTest.roadmap(dir.resolve("memory"));
        project = new DecisionRecord(dir.resolve("project"));
        own = DecisionRecord.besideRoadmap(roadmap);
        actions = new TicketActions(new RoadmapWriter(roadmap), own);
    }

    private DecisionRecord.Entry checked(String outcome, List<String> tickets, String tier) {
        String json = "{\"title\": \"the gate misreads a value assertion\", \"observed\": \"refused 6 times\", "
                + "\"suspected_cause\": \"contains() read as no assertion\", \"tier\": \"" + tier + "\", "
                + "\"definition_of_done\": \"a contains() call counts\"}";
        return project.append(RUN, DecisionRecord.Kind.DRAFT_CHECKED, "the gate misreads a value assertion", tickets,
                DraftChecker.KEPT + json + ("CORRECT".equals(outcome) ? DraftChecker.CORRECTION + "it is the test gate" : ""),
                "the run shows it", List.of(), new DecisionRecord.Check(outcome, List.of()), null);
    }

    private void review(DecisionRecord record, String decision, String assessment, String reason) throws Exception {
        Path file = record.file().resolveSibling(record.file().getFileName().toString().replace("decisions", "decision-reviews"));
        Files.writeString(file, "{\"decision\": \"" + decision + "\", \"assessment\": \"" + assessment + "\", \"reason\": \""
                + reason + "\", \"reviewer\": \"Claude\", \"at\": \"2026-11-22T02:00:00Z\"}\n",
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }

    @Test
    void aKeptDraftNamingNoTicketCreatesOne_inItsTier_withOneEntryLinkingBack(@TempDir Path dir) throws Exception {
        setUp(dir);
        var draft = checked("CORRECT", List.of(), "T1 correctness bug");

        var made = actions.act(draft, "firestarter").orElseThrow();

        assertThat(made.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CREATED);
        assertThat(made.tickets()).containsExactly("T1-BA");
        assertThat(made.follows()).isEqualTo(draft.id()).isEqualTo("2026-11-22_01-09-00#1");
        assertThat(made.id()).isEqualTo("T1-BA#1");
        String text = Files.readString(roadmap);
        assertThat(text).contains("- [ ] **T1-BA: the gate misreads a value assertion** -- **filed ",
                "by Autobuilder from the firestarter run started 2026-11-22T01:10:00.000+01:00 (archive 2026-11-22_01-09-00), "
                        + "decision `2026-11-22_01-09-00#1`; not yet reviewed**",
                "  - **Observed:** refused 6 times", "  - **The checker's correction:** it is the test gate",
                "  - **DoD (as drafted, to be sharpened before it is built):** a contains() call counts");
        assertThat(own.entries()).hasSize(1);
    }

    @Test
    void aKeptDraftNamingALiveTicketAppendsToIt_aClosedOneIsARecurrence_andAnUnkeptOneStaysAProposal(@TempDir Path dir)
            throws Exception {
        setUp(dir);
        var changed = actions.act(checked("KEEP", List.of("T1-B"), "T1"), "firestarter").orElseThrow();
        assertThat(changed.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CHANGED);
        assertThat(Files.readString(roadmap)).contains("- [ ] **T1-B: open one**\n  - why\n  - **",
                "Autobuilder (the firestarter run started", "observed again.** refused 6 times");

        var recurrence = actions.act(checked("KEEP", List.of("T1-AZ"), "T1"), "firestarter").orElseThrow();
        assertThat(recurrence.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CREATED);
        assertThat(recurrence.tickets()).containsExactly("T1-BA", "T1-AZ");
        assertThat(Files.readString(roadmap)).contains("**A recurrence of T1-AZ**, which is closed");

        assertThat(actions.act(checked("UNCHECKED", List.of(), "T1"), "firestarter")).isEmpty();
        assertThat(actions.act(checked("DROP", List.of(), "T1"), "firestarter")).isEmpty();
        assertThat(own.entries()).hasSize(2);
    }

    @Test
    void aReviewDisagreeingWithACreatedTicketRetractsIt_once(@TempDir Path dir) throws Exception {
        setUp(dir);
        var made = actions.act(checked("KEEP", List.of(), "T1"), "firestarter").orElseThrow();
        review(own, made.id(), "DISAGREE", "the gate is right: contains() on an Optional asserts nothing");

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_RETRACTED);
            assertThat(e.revises()).isEqualTo(made.id());
            assertThat(e.id()).isEqualTo("T1-BA#2");
        });
        assertThat(Files.readString(roadmap)).contains("- [r] **T1-BA: the gate misreads a value assertion**",
                "retracted by Autobuilder: the review by Claude disagreed** (decision `" + made.id() + "`): the gate is right");
        assertThat(Files.readString(roadmap.resolveSibling("roadmap-overview.md"))).contains("- [r] `T1-BA`");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
        // the same disagreement on the draft it came from: already retracted, nothing written twice
        review(project, made.follows(), "DISAGREE", "the same");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
        assertThat(Files.readString(roadmap).split("retracted by Autobuilder", -1)).hasSize(2);
    }

    @Test
    void aQuestionAndAnAgreementAreAppendedToTheTicket(@TempDir Path dir) throws Exception {
        setUp(dir);
        var made = actions.act(checked("KEEP", List.of(), "T4"), "firestarter").orElseThrow();
        review(own, made.id(), "QUESTION", "which test was it?");

        assertThat(actions.followReviews(project, "firestarter")).hasSize(1);
        assertThat(Files.readString(roadmap)).contains("a question from the review by Claude on decision `" + made.id()
                + "`:** which test was it?");
        assertThat(new RoadmapWriter(roadmap).find("T4-FA")).get().satisfies(t -> assertThat(t.live()).isTrue());
    }

    @Test
    void aReviewDisagreeingWithTheCheckerMakesTheWorkAfterAll_orWithdrawsWhatWasMade(@TempDir Path dir) throws Exception {
        setUp(dir);
        var dropped = checked("DROP", List.of(), "T2 policy");
        review(project, dropped.id(), "DISAGREE", "the draft is right; the checker misread the digest");
        var kept = checked("KEEP", List.of(), "T1");
        var made = actions.act(kept, "firestarter").orElseThrow();
        review(project, kept.id(), "DISAGREE", "nothing wrong here");

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).extracting(DecisionRecord.Entry::kind)
                .containsExactly(DecisionRecord.Kind.TICKET_CREATED, DecisionRecord.Kind.TICKET_RETRACTED);
        assertThat(followed.get(0).tickets()).containsExactly("T2-A");
        assertThat(followed.get(0).why()).contains("disagreed with the checker's DROP");
        assertThat(Files.readString(roadmap)).contains("**Filed after all, on the review:** the review by Claude disagreed "
                + "with the checker's DROP: the draft is right; the checker misread the digest");
        assertThat(followed.get(1).tickets()).containsExactly(made.tickets().get(0));
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
    }
}
