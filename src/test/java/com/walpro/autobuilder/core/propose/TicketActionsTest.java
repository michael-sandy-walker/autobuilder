package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.investigate.TicketInvestigator;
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
    /** What the stubbed investigation finds next (T4-FE); FILE by default. */
    private TicketInvestigator.Findings next;
    /** What the stubbed investigation was given, in order. */
    private final List<DecisionRecord.Entry> investigated = new java.util.ArrayList<>();

    static TicketInvestigator.Findings findings(TicketInvestigator.Outcome outcome, String ticket) {
        return new TicketInvestigator.Findings(outcome, ticket, "the type a constructor needs is never registered",
                List.of("com/walpro/autobuilder/analysis/structure/WiringFactsAnalyzer.java"),
                "the peer rule needs a same-package peer; the type has none",
                List.of(new DraftChecker.Citation("autobuilder.log", "boot gate result=BLOCKED", true, 14421)),
                "T3-CA: the same defect, closed", "T3-CA's peer rule (recorded 2026-08-24)", "derive the norm from the "
                + "injection site when no peer exists", "replay the run's tree: the repair fires and the jar boots",
                "the tree of run 2026-11-22_14-08-35 boots after the repair", outcome == TicketInvestigator.Outcome.PROPOSAL
                ? "no source path established" : null, List.of(), List.of(), null);
    }

    private void setUp(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("memory"));
        roadmap = RoadmapWriterTest.roadmap(dir.resolve("memory"));
        project = new DecisionRecord(dir.resolve("project"));
        own = DecisionRecord.besideRoadmap(roadmap);
        next = findings(TicketInvestigator.Outcome.FILE, null);
        actions = new TicketActions(new RoadmapWriter(roadmap), own, project, e -> {
            investigated.add(e);
            return next;
        });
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
        assertThat(text).contains("- [ ] **T1-BA: the type a constructor needs is never registered** "
                        + "(`com/walpro/autobuilder/analysis/structure/WiringFactsAnalyzer.java`) -- **filed ",
                "by Autobuilder from the firestarter run started 2026-11-22T01:10:00.000+01:00 (archive 2026-11-22_01-09-00), "
                        + "decision `2026-11-22_01-09-00#1`; not yet reviewed**",
                "  - **Observed (as drafted from the run):** refused 6 times",
                "  - **Cause (investigated by reading the run, Autobuilder's code, the roadmap and the recorded lessons (T4-FE)):** "
                        + "the peer rule needs a same-package peer",
                "  - **Rests on:** `autobuilder.log:14421` \"boot gate result=BLOCKED\"",
                "  - **Related tickets:** T3-CA: the same defect, closed", "  - **Recorded decisions:** T3-CA's peer rule",
                "  - **Fix direction:** derive the norm", "  - **Instrument:** replay the run's tree",
                "  - **DoD:** the tree of run 2026-11-22_14-08-35 boots after the repair");
        assertThat(made.read()).singleElement().satisfies(r -> assertThat(r.line()).isEqualTo(14421));
        assertThat(own.entries()).hasSize(1);
    }

    @Test
    void theInvestigationDecides_appendToALiveTicket_aRecurrenceOfAClosedOne_orAProposalThatFilesNothing(@TempDir Path dir)
            throws Exception {
        setUp(dir);
        next = findings(TicketInvestigator.Outcome.APPEND, "T1-B");
        var changed = actions.act(checked("KEEP", List.of(), "T1"), "firestarter").orElseThrow();
        assertThat(changed.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CHANGED);
        assertThat(changed.id()).isEqualTo("T1-B#1");
        assertThat(Files.readString(roadmap)).contains("- [ ] **T1-B: open one**\n  - why\n  - **",
                "observed again.** refused 6 times -- Cause, investigated", "-- Instrument: replay the run's tree");

        next = findings(TicketInvestigator.Outcome.RECURRENCE, "T1-AZ");
        var recurrence = actions.act(checked("KEEP", List.of(), "T1"), "firestarter").orElseThrow();
        assertThat(recurrence.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CREATED);
        assertThat(recurrence.tickets()).containsExactly("T1-BA", "T1-AZ");
        assertThat(Files.readString(roadmap)).contains("**A recurrence of T1-AZ**, which is closed: read it first.");

        next = findings(TicketInvestigator.Outcome.PROPOSAL, null);
        String before = Files.readString(roadmap);
        var draft = checked("KEEP", List.of(), "T1");
        assertThat(actions.act(draft, "firestarter")).isEmpty();
        assertThat(Files.readString(roadmap)).isEqualTo(before);
        assertThat(project.entries()).last().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.DRAFT_INVESTIGATED);
            assertThat(e.follows()).isEqualTo(draft.id());
            assertThat(e.why()).isEqualTo("no source path established");
        });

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
        assertThat(Files.readString(roadmap)).contains("- [r] **T1-BA: the type a constructor needs is never registered**",
                "retracted by Autobuilder: the review by Claude disagreed** (decision `" + made.id() + "`): the gate is right");
        assertThat(Files.readString(roadmap.resolveSibling("roadmap-overview.md"))).contains("- [r] `T1-BA`");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
        // the same disagreement on the draft it came from: already retracted, nothing written twice
        review(project, made.follows(), "DISAGREE", "the same");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
        assertThat(Files.readString(roadmap).split("retracted by Autobuilder", -1)).hasSize(2);
    }

    /** T1-GX#7, 2026-11-25: a closure the review disagrees with re-opens the ticket, once. */
    @Test
    void aReviewDisagreeingWithAClosureReopensTheTicket_once(@TempDir Path dir) throws Exception {
        setUp(dir);
        assertThat(new RoadmapWriter(roadmap).find("T1-AZ")).get().satisfies(t -> assertThat(t.live()).isFalse());
        var closed = own.append(null, DecisionRecord.Kind.TICKET_CLOSED, "Autobuilder closed T1-AZ", List.of("T1-AZ"),
                "closed on the evidence of the final tree", "the check held", List.of(), null, null);
        review(own, closed.id(), "DISAGREE", "the guard runs on every merge");

        assertThat(actions.followReviews(project, "firestarter")).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CHANGED);
            assertThat(e.decision()).isEqualTo("re-opened T1-AZ (marker [ ])");
            assertThat(e.revises()).isEqualTo(closed.id());
        });
        assertThat(new RoadmapWriter(roadmap).find("T1-AZ")).get().satisfies(t -> assertThat(t.live()).isTrue());
        assertThat(Files.readString(roadmap)).contains("re-opened by Autobuilder: the review by Claude disagreed with its closure**"
                + " (decision `" + closed.id() + "`): the guard runs on every merge");
        assertThat(Files.readString(roadmap.resolveSibling("roadmap-overview.md"))).contains("- [ ] `T1-AZ`");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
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

    /** Field 2026-11-22: the review's reason reaches the investigation, and a disagreement is followed where it points. */
    @Test
    void theReviewsReasonReachesTheInvestigation_aProposalIsReinvestigated_andARetractionIsReconsidered(@TempDir Path dir)
            throws Exception {
        setUp(dir);
        // a proposal the review disagrees with: investigated once more, the reason given
        next = findings(TicketInvestigator.Outcome.PROPOSAL, null);
        var kept = checked("KEEP", List.of(), "T1");
        assertThat(actions.act(kept, "firestarter")).isEmpty();
        var proposal = project.entries().get(project.entries().size() - 1);
        review(project, proposal.id(), "DISAGREE", "it is T1-B's fault, seen again");
        next = findings(TicketInvestigator.Outcome.APPEND, "T1-B");

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).singleElement().satisfies(e -> assertThat(e.tickets()).containsExactly("T1-B"));
        assertThat(investigated.get(investigated.size() - 1).why()).contains("disagreed: it is T1-B's fault, seen again");
        assertThat(Files.readString(roadmap)).contains("observed again.** refused 6 times");

        // a ticket the review says is a duplicate: retracted, then the draft reconsidered with the reason
        next = findings(TicketInvestigator.Outcome.FILE, null);
        var made = actions.act(checked("KEEP", List.of(), "T1"), "firestarter").orElseThrow();
        review(own, made.id(), "DISAGREE", "a duplicate: the evidence belongs on T1-B");
        next = findings(TicketInvestigator.Outcome.APPEND, "T1-B");

        actions.followReviews(project, "firestarter");

        assertThat(new RoadmapWriter(roadmap).find(made.tickets().get(0))).get().satisfies(t -> assertThat(t.live()).isFalse());
        assertThat(investigated.get(investigated.size() - 1).why()).contains("a duplicate: the evidence belongs on T1-B");
        assertThat(own.entries()).extracting(DecisionRecord.Entry::kind).endsWith(
                DecisionRecord.Kind.TICKET_RETRACTED, DecisionRecord.Kind.TICKET_CHANGED);
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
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

    /**
     * T6-Y: an AGREE or QUESTION on a draft leaves the draft as it is and appends the review to each live ticket its
     * REASON names -- not the draft's own ticket field, not a closed or unknown id -- once; a reason naming none writes
     * nothing. A DISAGREE is followed as before.
     */
    @Test
    void anAgreementOnADraft_isAppendedToTheLiveTicketsItsReasonNames_once(@TempDir Path dir) throws Exception {
        setUp(dir);
        var dropped = checked("DROP", List.of("T1-AZ"), "T2 policy");
        review(project, dropped.id(), "AGREE", "right not to file; it belongs to T1-B, as the closed T1-AZ did and T9-Q never did; T1-B again");
        var unnamed = checked("DROP", List.of("T1-B"), "T2 policy");
        review(project, unnamed.id(), "AGREE", "right not to file");
        var onlyClosed = checked("UNCHECKED", List.of(), "T2 policy");
        review(project, onlyClosed.id(), "QUESTION", "is this not what T1-AZ fixed, or T4-EZ?");
        String before = Files.readString(roadmap);

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).hasSize(2);
        assertThat(followed.get(0).kind()).isEqualTo(DecisionRecord.Kind.TICKET_CHANGED);
        assertThat(followed.get(0).tickets()).containsExactly("T1-B");
        assertThat(followed.get(0).revises()).isEqualTo(dropped.id());
        assertThat(followed.get(0).follows()).isEqualTo("review of " + dropped.id() + " at 2026-11-22T02:00:00Z");
        assertThat(followed.get(1).tickets()).containsExactly("T4-EZ");
        String after = Files.readString(roadmap);
        assertThat(after.split("agreed with leaving draft", -1)).hasSize(2);
        assertThat(after).contains("the review by Claude agreed with leaving draft `" + dropped.id() + "` from the "
                + "firestarter run started 2026-11-22T01:10:00.000+01:00 (archive 2026-11-22_01-09-00) as it is, and named "
                + "this ticket.** The draft: \"the gate misreads a value assertion\". The review: right not to file; it "
                + "belongs to T1-B");
        assertThat(after).contains("a question from the review by Claude on draft `" + onlyClosed.id() + "`");
        // the closed ticket is not written to
        assertThat(after.substring(after.indexOf("**T1-AZ:"), after.indexOf("**T1-B:")))
                .isEqualTo(before.substring(before.indexOf("**T1-AZ:"), before.indexOf("**T1-B:")));
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
        assertThat(Files.readString(roadmap)).isEqualTo(after);
    }

    /**
     * T1-HB: following a review, what a fresh investigation decided (a ticket made after all, evidence appended to
     * another ticket, a draft left unfiled) is recorded as investigated, so it is reviewed in its turn; carrying a
     * review out (a retraction, an appended review note) is not.
     */
    @Test
    void aFollowUpRecordsWhetherAnInvestigationDecidedIt(@TempDir Path dir) throws Exception {
        setUp(dir);
        var dropped = checked("DROP", List.of(), "T2 policy");
        review(project, dropped.id(), "DISAGREE", "the draft is right");
        var kept = checked("KEEP", List.of(), "T1");
        var made = actions.act(kept, "firestarter").orElseThrow();
        assertThat(made.investigated()).isTrue();
        review(own, made.id(), "DISAGREE", "a duplicate: the evidence belongs on T1-B");
        next = findings(TicketInvestigator.Outcome.APPEND, "T1-B");

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).extracting(DecisionRecord.Entry::kind)
                .containsExactly(DecisionRecord.Kind.TICKET_RETRACTED, DecisionRecord.Kind.TICKET_CHANGED);
        assertThat(followed.get(0).investigated()).isNull();   // the retraction carries the review out
        assertThat(followed.get(1).investigated()).isTrue();   // the dropped draft, appended to T1-B after all
        var reconsidered = own.entries().stream().filter(e -> e.follows() != null
                && e.follows().endsWith("(reconsidered)")).findFirst().orElseThrow();
        assertThat(reconsidered.investigated()).isTrue();      // where the retracted ticket's evidence went

        review(own, followed.get(1).id(), "AGREE", "right ticket");
        var noted = actions.followReviews(project, "firestarter");
        assertThat(noted).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CHANGED);
            assertThat(e.investigated()).isNull();
        });
        assertThat(Files.readString(own.file())).contains("\"investigated\":true");
    }

    /** 2026-11-23: a review revised before Autobuilder followed it is followed once, with the newer reason. */
    @Test
    void aRevisedReviewIsNotFollowed_onlyTheRevisionIs(@TempDir Path dir) throws Exception {
        setUp(dir);
        var dropped = checked("DROP", List.of(), "T2 policy");
        review(project, dropped.id(), "DISAGREE", "the first wording");
        Path file = project.file().resolveSibling("decision-reviews.ndjson");
        Files.writeString(file, "{\"decision\": \"" + dropped.id() + "\", \"assessment\": \"DISAGREE\", \"reason\": "
                + "\"the reworded reason, pointing at a recurrence\", \"reviewer\": \"operator\", "
                + "\"at\": \"2026-11-22T03:00:00Z\", \"revises\": \"2026-11-22T02:00:00Z\"}\n",
                java.nio.file.StandardOpenOption.APPEND);

        var followed = actions.followReviews(project, "firestarter");

        assertThat(followed).hasSize(1);
        assertThat(followed.get(0).why()).contains("the reworded reason, pointing at a recurrence")
                .doesNotContain("the first wording");
        assertThat(actions.followReviews(project, "firestarter")).isEmpty();
    }

    /** T4-FJ: the operator's finding is investigated like a kept draft, and the ticket says whose words it carries. */
    @Test
    void anOperatorsFindingIsInvestigatedAndFiled_namedAsTheOperators(@TempDir Path dir) throws Exception {
        setUp(dir);
        var finding = project.append(RUN, DecisionRecord.Kind.OPERATOR_FINDING,
                "the planner adds subgoals under a goal it has already marked finished", List.of(),
                ProposeStep.OPERATOR + "{\"title\": \"the planner adds subgoals under a finished goal\", \"observed\": "
                        + "\"four subgoals were added 0.2 s after their parent was marked finished\", \"tier\": \"\"}",
                "the operator's finding", List.of(), new DecisionRecord.Check("OPERATOR", List.of()), null,
                "2026-11-23_15-51-06#1");

        var made = actions.act(finding, "edit-hunks-withheld").orElseThrow();

        assertThat(investigated).containsExactly(finding);
        assertThat(made.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CREATED);
        assertThat(made.follows()).isEqualTo(finding.id());
        assertThat(Files.readString(roadmap)).contains(
                "**Observed (as the operator wrote it):** four subgoals were added 0.2 s after their parent was marked finished",
                "written by the operator in the Observatory (the operator's finding in the Observatory about the "
                        + "edit-hunks-withheld run");
    }

    /** T4-FJ: with no project, a finding that stays a proposal is recorded beside the roadmap. */
    @Test
    void anOperatorsFindingWithNoProjectThatStaysAProposal_isRecordedBesideTheRoadmap(@TempDir Path dir) throws Exception {
        setUp(dir);
        actions = new TicketActions(new RoadmapWriter(roadmap), own, null, e -> {
            investigated.add(e);
            return findings(TicketInvestigator.Outcome.PROPOSAL, null);
        });
        var finding = own.append(new DecisionRecord.Run("autobuilder", null, "2026-11-23T17:00:00+01:00", null, null),
                DecisionRecord.Kind.OPERATOR_FINDING, "a vague idea", List.of(),
                ProposeStep.OPERATOR + "{\"title\": \"a vague idea\", \"observed\": \"something feels slow\"}",
                "the operator's finding", List.of(), new DecisionRecord.Check("OPERATOR", List.of()), null, null);

        assertThat(actions.act(finding, null)).isEmpty();

        assertThat(own.entries()).last().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.DRAFT_INVESTIGATED);
            assertThat(e.follows()).isEqualTo(finding.id());
        });
    }

    /**
     * 2026-11-25, decision 2026-11-25_02-06-37#2: a review disagreeing with the investigation of an operator's finding
     * used to be dropped (only a checker's draft was looked for); now the finding is investigated once more, with the
     * review's reason -- in a project's record and beside the roadmap alike.
     */
    @Test
    void aReviewDisagreeingWithTheInvestigationOfAnOperatorsFinding_investigatesItOnceMore(@TempDir Path dir) throws Exception {
        setUp(dir);
        next = findings(TicketInvestigator.Outcome.PROPOSAL, null);
        var finding = project.append(RUN, DecisionRecord.Kind.OPERATOR_FINDING, "something is still missing", List.of(),
                ProposeStep.OPERATOR + "{\"title\": \"something is still missing\", \"observed\": \"the test was rewritten 12 times\"}",
                "the operator's finding", List.of(), new DecisionRecord.Check("OPERATOR", List.of()), null, null);
        assertThat(actions.act(finding, "carry")).isEmpty();
        var leftAProposal = project.entries().get(project.entries().size() - 1);
        assertThat(leftAProposal.kind()).isEqualTo(DecisionRecord.Kind.DRAFT_INVESTIGATED);

        next = findings(TicketInvestigator.Outcome.FILE, null);
        review(project, leftAProposal.id(), "DISAGREE", "accepted changes never run the tests they add");
        var made = actions.followReviews(project, "carry");

        assertThat(made).singleElement().satisfies(e -> assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_CREATED));
        assertThat(investigated).last().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.OPERATOR_FINDING);
            assertThat(e.why()).contains("disagreed: accepted changes never run the tests they add");
        });
        assertThat(actions.followReviews(project, "carry")).isEmpty();

        // beside the roadmap: a finding with no project, its investigation in Autobuilder's own record
        actions = new TicketActions(new RoadmapWriter(roadmap), own, null, e -> { investigated.add(e); return next; });
        next = findings(TicketInvestigator.Outcome.PROPOSAL, null);
        var bare = own.append(new DecisionRecord.Run("autobuilder", null, "2026-11-25T11:00:00+01:00", null, null),
                DecisionRecord.Kind.OPERATOR_FINDING, "a second idea", List.of(),
                ProposeStep.OPERATOR + "{\"title\": \"a second idea\", \"observed\": \"x\"}",
                "the operator's finding", List.of(), new DecisionRecord.Check("OPERATOR", List.of()), null, null);
        assertThat(actions.act(bare, null)).isEmpty();
        var ownProposal = own.entries().get(own.entries().size() - 1);
        int before = investigated.size();
        review(own, ownProposal.id(), "DISAGREE", "look again");
        actions.followReviews(null, null);
        assertThat(investigated).hasSize(before + 1);
        assertThat(investigated.get(before).id()).isEqualTo(bare.id());
    }
}
