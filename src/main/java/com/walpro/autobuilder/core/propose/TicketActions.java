package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.investigate.TicketInvestigator;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-EZ: Autobuilder acts on its own roadmap -- the user, 2026-11-21: it "may close or change our tickets on its own.
 * It doesn't need my go (but it should be monitored reasonably). ... when writing prioritize appending."
 *
 * <p><b>Acting on a checked draft.</b> A draft the checker kept (KEEP, CORRECT) becomes roadmap work: when it names a
 * live ticket, the run's evidence is appended to that ticket; otherwise -- no ticket named, or the one named is closed
 * (then it is a recurrence) -- a ticket is created. A draft the checker left UNCHECKED or DROPPED stays a proposal in
 * the record, for the review to take up.
 *
 * <p><b>Following the review</b> (M-H: a Claude session or the operator appends an assessment beside an entry, from
 * {@code scripts/review_decisions.py} or the Observatory). On Autobuilder's own ticket decisions: DISAGREE on a ticket it
 * created retracts it ({@code [r]}: the diagnosis was wrong), DISAGREE on a note it appended withdraws the note,
 * QUESTION appends the question to the ticket, AGREE appends that it was reviewed. On a checked draft in a project's
 * record: DISAGREE with a checker that kept it retracts what was made of it; DISAGREE with a checker that did not keep
 * it makes the roadmap work after all; AGREE or QUESTION on a draft appends the review to each live ticket its reason
 * names (T6-Y), and writes nothing when it names none. Each review is followed once.
 *
 * <p>Every write leaves exactly one entry in Autobuilder's own record (beside the roadmap), naming the ticket and the
 * decision it follows from. Nothing is removed from the roadmap: a retraction changes the marker and says why.
 */
@Slf4j
public final class TicketActions {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern TIER = Pattern.compile("T(\\d)");
    /** A ticket id as a review names it in prose. */
    private static final Pattern TICKET_ID = Pattern.compile("\\bT[1-6]-[A-Z]{1,3}\\b");
    private static final String BY = "Autobuilder";

    private final RoadmapWriter roadmap;
    private final DecisionRecord own;
    private final DecisionRecord project;
    private final Function<DecisionRecord.Entry, TicketInvestigator.Findings> investigate;

    /**
     * @param project     the project's record, where the drafts are and where a draft that stays a proposal after its
     *                    investigation is recorded; null when there is none
     * @param investigate T4-FE: investigates a draft before anything is filed from it (null findings = not investigated:
     *                    nothing is filed)
     */
    public TicketActions(RoadmapWriter roadmap, DecisionRecord own, DecisionRecord project,
                         Function<DecisionRecord.Entry, TicketInvestigator.Findings> investigate) {
        this.roadmap = roadmap;
        this.own = own;
        this.project = project;
        this.investigate = investigate;
    }

    /** What a draft asks for, as recorded in its entry. */
    record Draft(String title, String observed, String cause, String tier, String dod, String correction) {
    }

    /** Acts on one checked draft; returns the entry of the write, empty when the draft stays a proposal. */
    public Optional<DecisionRecord.Entry> act(DecisionRecord.Entry checked, String projectName) {
        // T4-FJ: the operator vouches for their own finding; it is investigated like a kept draft
        if (checked.kind() == DecisionRecord.Kind.OPERATOR_FINDING) {
            return write(checked, projectName, "the operator asked Autobuilder to look into it", null);
        }
        String outcome = checked.checker() == null ? null : checked.checker().outcome();
        if (!"KEEP".equals(outcome) && !"CORRECT".equals(outcome)) return Optional.empty();
        return write(checked, projectName, "the checker " + outcome + ": " + checked.why(), null);
    }

    /**
     * Writes what the investigation of a draft established (T4-FE): a ticket created, an open one appended to, a closed
     * one's recurrence filed -- or nothing, the draft staying a proposal, recorded beside it with the reason.
     *
     * @param reviewKey the review that made this write, when one did: it becomes the entry's {@code follows} (so it is
     *                  followed once) and the draft its {@code revises}; null when the checker's outcome made it
     */
    private Optional<DecisionRecord.Entry> write(DecisionRecord.Entry checked, String projectName, String why,
                                                 String reviewKey) {
        String follows = reviewKey != null ? reviewKey : checked.id();
        String revises = reviewKey != null ? checked.id() : null;
        Draft d = draft(checked);
        boolean operator = checked.kind() == DecisionRecord.Kind.OPERATOR_FINDING;
        DecisionRecord.Run r = checked.run();
        String source = operator
                ? "the operator's finding in the Observatory" + (projectName == null ? "" : " about the " + projectName
                        + " run" + (r == null || r.started() == null ? "" : " started " + r.started()))
                        + ", decision `" + checked.id() + "`"
                : "the " + projectName + " run started " + r.started()
                        + (r.archive() == null ? "" : " (archive " + r.archive() + ")")
                        + ", decision `" + checked.id() + "`";
        TicketInvestigator.Findings f = investigate == null ? null : investigate.apply(checked);
        if (f == null || f.outcome() == TicketInvestigator.Outcome.PROPOSAL) {
            String reason = f == null ? "not investigated" : f.reason();
            log.info("T4-FE: draft '{}' stays a proposal -- {}", d.title(), reason);
            // an operator's finding with no project is recorded beside the roadmap, where the finding itself is
            DecisionRecord where = project != null ? project : operator ? own : null;
            if (where != null) {
                where.append(checked.run(), DecisionRecord.Kind.DRAFT_INVESTIGATED, checked.on(), checked.tickets(),
                        "stays a proposal: not filed", reason, List.of(), null, revises, follows, f != null);
            }
            return Optional.empty();
        }
        List<DecisionRecord.Read> read = new ArrayList<>();
        f.restsOn().forEach(c -> read.add(new DecisionRecord.Read(c.source(), c.line(), c.text(), c.holds())));
        String rests = f.restsOn().stream().limit(4)
                .map(c -> "`" + c.source() + ":" + c.line() + "` \"" + cut(c.text(), 200) + "\"")
                .reduce((a, b) -> a + "; " + b).orElse("");
        String where = f.where().stream().map(w -> "`" + w + "`").reduce((a, b) -> a + ", " + b).orElse("");
        String investigated = "investigated by reading the run, Autobuilder's code, the roadmap and the recorded lessons "
                + "(T4-FE)";
        if (f.outcome() == TicketInvestigator.Outcome.APPEND) {
            String id = f.ticket();
            String note = "**" + today() + ", " + BY + " (" + source + "): observed again.** " + d.observed()
                    + " -- Cause, " + investigated + ": " + f.cause() + " -- Rests on: " + rests
                    + " -- Fix direction: " + f.fix() + " -- Instrument: " + f.instrument();
            roadmap.append(id, note);
            log.info("T4-EZ: appended the run's evidence to {}", id);
            return Optional.of(own.append(checked.run(), DecisionRecord.Kind.TICKET_CHANGED, id + ": " + f.title(),
                    List.of(id), "appended the run's evidence to " + id, why, read, null, revises, follows, true));
        }
        String recurrence = f.outcome() == TicketInvestigator.Outcome.RECURRENCE ? f.ticket() : null;
        List<String> body = new ArrayList<>();
        body.add((operator ? "**Observed (as the operator wrote it):** " : "**Observed (as drafted from the run):** ")
                + d.observed());
        if (recurrence != null) body.add("**A recurrence of " + recurrence + "**, which is closed: read it first.");
        body.add("**Cause (" + investigated + "):** " + f.cause());
        body.add("**Rests on:** " + rests);
        body.add("**Related tickets:** " + f.related());
        body.add("**Recorded decisions:** " + f.decisions());
        body.add("**Fix direction:** " + f.fix());
        body.add("**Instrument:** " + f.instrument());
        body.add("**DoD:** " + f.dod());
        if (reviewKey != null) body.add("**Filed after all, on the review:** " + why);
        body.add(operator
                ? "**How it came about:** written by the operator in the Observatory (" + source + ", T4-FJ), "
                        + investigated + ", filed under T4-EZ; reviewed after the fact (M-H), not before."
                : "**How it came about:** drafted by " + BY + " from " + source + " (T4-FC), checked by reading the run "
                        + "(T4-FA: " + checked.checker().outcome() + "), " + investigated + ", filed under T4-EZ; reviewed "
                        + "after the fact (M-H), not before.");
        String reviewed = reviewKey != null ? "filed on a review" : "not yet reviewed";
        String id = roadmap.create(tier(d.tier()), f.title(), where, "filed " + today() + " by " + BY + " from " + source
                + "; " + reviewed, body, f.title() + "; filed " + today() + " by " + BY + ", " + reviewed);
        log.info("T4-EZ: created {} -- {}", id, f.title());
        List<String> tickets = recurrence == null ? List.of(id) : List.of(id, recurrence);
        return Optional.of(own.append(checked.run(), DecisionRecord.Kind.TICKET_CREATED, id + ": " + f.title(),
                tickets, "created " + id + (recurrence == null ? "" : " (a recurrence of " + recurrence + ")"), why,
                read, null, revises, follows, true));
    }

    private static String cut(String s, int n) {
        String t = s == null ? "" : s.strip();
        return t.length() <= n ? t : t.substring(0, n) + " ...";
    }

    /**
     * Follows every review not yet followed: those beside Autobuilder's own record, and those beside the given
     * project's record (its checked drafts). Returns the entries written.
     */
    public List<DecisionRecord.Entry> followReviews(DecisionRecord projectRecord, String project) {
        List<DecisionRecord.Entry> written = new ArrayList<>();
        Set<String> followed = new HashSet<>();
        for (DecisionRecord.Entry e : own.entries()) if (e.follows() != null) followed.add(e.follows());
        if (projectRecord != null) {
            for (DecisionRecord.Entry e : projectRecord.entries()) if (e.follows() != null) followed.add(e.follows());
        }
        List<DecisionRecord.Entry> mine = own.entries();
        for (DecisionRecord.Review r : own.reviews()) {
            String key = key(r);
            if (followed.contains(key) || revised(r, own.reviews())) continue;
            mine.stream().filter(e -> e.id().equals(r.decision())).findFirst()
                    .flatMap(e -> e.kind() == DecisionRecord.Kind.DRAFT_INVESTIGATED
                            ? followDraft(e, r, key, project) : followOwn(e, r, key)).ifPresent(written::add);
            followed.add(key);
        }
        if (projectRecord != null) {
            List<DecisionRecord.Entry> drafts = projectRecord.entries();
            List<DecisionRecord.Review> reviews = projectRecord.reviews();
            for (DecisionRecord.Review r : reviews) {
                String key = key(r);
                if (followed.contains(key) || revised(r, reviews)) continue;
                drafts.stream().filter(e -> e.id().equals(r.decision()) && (e.kind() == DecisionRecord.Kind.DRAFT_CHECKED
                                || e.kind() == DecisionRecord.Kind.DRAFT_INVESTIGATED))
                        .findFirst().flatMap(e -> followDraft(e, r, key, project)).ifPresent(written::add);
                followed.add(key);
            }
        }
        return written;
    }

    /**
     * Whether a later review of the same decision revises this one: the newer counts, so the revised one is not
     * followed (2026-11-23: an operator's DISAGREE reworded before Autobuilder followed it would otherwise have sent the
     * draft to investigation twice, once with each reason).
     */
    static boolean revised(DecisionRecord.Review r, List<DecisionRecord.Review> all) {
        return r.at() != null && all.stream().anyMatch(o -> r.decision() != null && r.decision().equals(o.decision())
                && r.at().equals(o.revises()));
    }

    /** A review's key: the decision it is about and when it was appended -- one follow-up per review. */
    static String key(DecisionRecord.Review r) {
        return "review of " + r.decision() + " at " + r.at();
    }

    private Optional<DecisionRecord.Entry> followOwn(DecisionRecord.Entry e, DecisionRecord.Review r, String key) {
        if (e.tickets().isEmpty()) return Optional.empty();
        String id = e.tickets().get(0);
        String who = "the review by " + r.reviewer();
        String reason = r.reason() == null ? "" : r.reason();
        String assessment = r.assessment() == null ? "" : r.assessment();
        if (assessment.equals("DISAGREE") && e.kind() == DecisionRecord.Kind.TICKET_CREATED) {
            // already retracted (the review of the draft it came from, or an earlier one): nothing more to do
            if (roadmap.find(id).map(t -> !t.live()).orElse(true)) return Optional.empty();
            roadmap.mark(id, 'r', "**" + today() + ", retracted by " + BY + ": " + who + " disagreed** (decision `"
                    + e.id() + "`): " + reason);
            log.info("T4-EZ: retracted {} after {} disagreed", id, who);
            DecisionRecord.Entry retracted = own.append(null, DecisionRecord.Kind.TICKET_RETRACTED, id, List.of(id),
                    "retracted " + id + " (marker [r])", who + " disagreed: " + reason, List.of(), null, e.id(), key);
            reconsider(e, who, reason, key);
            return Optional.of(retracted);
        }
        if (assessment.equals("DISAGREE") && e.kind() == DecisionRecord.Kind.TICKET_CLOSED) {
            // A closure the review disagrees with is undone: the ticket is open again, with the reason on it. It used to be
            // followed as "withdraws its note" and the ticket stayed [x] (T1-GX#7, 2026-11-25: closed on its stated check,
            // the review found the change wrong).
            if (roadmap.find(id).map(t -> t.live()).orElse(true)) return Optional.empty();
            roadmap.mark(id, ' ', "**" + today() + ", re-opened by " + BY + ": " + who + " disagreed with its closure** (decision `"
                    + e.id() + "`): " + reason);
            log.info("T4-FG: re-opened {} after {} disagreed with its closure", id, who);
            return Optional.of(own.append(null, DecisionRecord.Kind.TICKET_CHANGED, id, List.of(id),
                    "re-opened " + id + " (marker [ ])", who + " disagreed with the closure: " + reason, List.of(), null,
                    e.id(), key));
        }
        String note = switch (assessment) {
            case "DISAGREE" -> "**" + today() + ", " + BY + " withdraws its note of " + e.at().toString().substring(0, 10)
                    + " (decision `" + e.id() + "`): " + who + " disagreed.** " + reason;
            case "QUESTION" -> "**" + today() + ", a question from " + who + " on decision `" + e.id() + "`:** " + reason;
            case "AGREE" -> "**" + today() + ", reviewed: " + who + " agreed with decision `" + e.id() + "`.** " + reason;
            default -> null;
        };
        if (note == null || !roadmap.append(id, note)) return Optional.empty();
        return Optional.of(own.append(null, DecisionRecord.Kind.TICKET_CHANGED, id, List.of(id),
                "appended " + who + "'s " + assessment.toLowerCase() + " to " + id, reason, List.of(), null, e.id(), key));
    }

    /**
     * T6-Y: an AGREE or QUESTION on a draft leaves the draft as it is, but what its reason says about a ticket belongs
     * on that ticket. It used to write nothing: on 2026-11-26 seventeen confirmed reviews were followed with
     * "followed 0 review(s)" while four of them named where the draft belonged (T4-DS, T4-EU). The tickets are those the
     * REVIEW names, and only live ones -- the drafts' own ticket fields named closed or absent tickets. One entry for
     * the write, following the review, so it is followed once and counts as carried out.
     */
    private Optional<DecisionRecord.Entry> noteOnNamedTickets(DecisionRecord.Entry draft, DecisionRecord.Review r,
                                                              String key, String project) {
        String assessment = r.assessment() == null ? "" : r.assessment();
        if (!assessment.equals("AGREE") && !assessment.equals("QUESTION")) return Optional.empty();
        String reason = r.reason() == null ? "" : r.reason();
        List<String> named = new ArrayList<>();
        Matcher m = TICKET_ID.matcher(reason);
        while (m.find()) {
            String id = m.group();
            if (!named.contains(id) && roadmap.find(id).map(RoadmapWriter.Ticket::live).orElse(false)) named.add(id);
        }
        if (named.isEmpty()) return Optional.empty();
        DecisionRecord.Run run = draft.run();
        String from = run == null ? "" : " from the " + (project != null ? project : run.project()) + " run started "
                + run.started() + (run.archive() == null ? "" : " (archive " + run.archive() + ")");
        String who = "the review by " + r.reviewer();
        String head = assessment.equals("AGREE")
                ? who + " agreed with leaving draft `" + draft.id() + "`" + from + " as it is, and named this ticket"
                : "a question from " + who + " on draft `" + draft.id() + "`" + from + ", naming this ticket";
        String note = "**" + today() + ", " + head + ".** The draft: \"" + cut(draft.on(), 200) + "\". The review: " + reason;
        List<String> written = new ArrayList<>();
        for (String id : named) if (roadmap.append(id, note)) written.add(id);
        if (written.isEmpty()) return Optional.empty();
        log.info("T6-Y: appended {} of draft {} to {}", assessment.toLowerCase(), draft.id(), written);
        return Optional.of(own.append(run, DecisionRecord.Kind.TICKET_CHANGED, String.join(", ", written) + ": " + draft.on(),
                written, "appended " + who + "'s " + assessment.toLowerCase() + " of draft " + draft.id() + " to "
                        + String.join(", ", written), reason, List.of(), null, draft.id(), key));
    }

    /**
     * After a retraction: the draft it was made from is investigated once more, the review's reason given to the
     * investigation -- so evidence that belongs on another ticket lands there (field, 2026-11-22: a duplicate of
     * deferred T2-FF retracted, its evidence still owed to T2-FF).
     */
    private void reconsider(DecisionRecord.Entry made, String who, String reason, String key) {
        if (project == null) return;
        String source = made.revises() != null ? made.revises() : made.follows();
        project.entries().stream().filter(d -> d.id().equals(source) && d.kind() == DecisionRecord.Kind.DRAFT_CHECKED)
                .findFirst().ifPresent(d -> write(withReview(d, who, reason), d.run().project(),
                        who + " disagreed with what was made of this draft: " + reason, key + " (reconsidered)"));
    }

    /** The draft as its investigation reads it, the review's reason added to what the checker said. */
    static DecisionRecord.Entry withReview(DecisionRecord.Entry d, String who, String reason) {
        return new DecisionRecord.Entry(d.id(), d.at(), d.run(), d.kind(), d.on(), d.tickets(), d.decision(),
                d.why() + "\n\nThe review (" + who + ") disagreed: " + reason, d.read(), d.checker(), d.revises(),
                d.follows(), d.investigated());
    }

    private Optional<DecisionRecord.Entry> followDraft(DecisionRecord.Entry draft, DecisionRecord.Review r, String key,
                                                       String project) {
        if (!"DISAGREE".equals(r.assessment())) return noteOnNamedTickets(draft, r, key, project);
        if (draft.kind() == DecisionRecord.Kind.DRAFT_INVESTIGATED) {
            // the investigation left it a proposal and the review disagrees: investigate once more, with the reason
            String source = draft.revises() != null ? draft.revises() : draft.follows();
            // What the investigation was of: a checked draft, or an operator's finding from the Observatory (T4-FJ) --
            // the latter used to match nothing here, so a disagreement with its investigation was dropped in silence
            // (2026-11-25, decision 2026-11-25_02-06-37#2). A finding with no project is recorded beside the roadmap.
            return java.util.stream.Stream.concat(this.project == null ? java.util.stream.Stream.empty()
                            : this.project.entries().stream(), own.entries().stream())
                    .filter(d -> d.id().equals(source) && (d.kind() == DecisionRecord.Kind.DRAFT_CHECKED
                            || d.kind() == DecisionRecord.Kind.OPERATOR_FINDING)).findFirst()
                    .flatMap(d -> write(withReview(d, "the review by " + r.reviewer(), r.reason()), project,
                            "the review by " + r.reviewer() + " disagreed with leaving it a proposal: " + r.reason(), key));
        }
        String outcome = draft.checker() == null ? "" : draft.checker().outcome();
        boolean actedOn = outcome.equals("KEEP") || outcome.equals("CORRECT");
        String who = "the review by " + r.reviewer();
        if (actedOn) {
            // what was made of the draft is withdrawn: its own decision, followed as if reviewed itself
            for (DecisionRecord.Entry made : own.entries()) {
                if (draft.id().equals(made.follows()) || draft.id().equals(made.revises())) {
                    return followOwn(made, new DecisionRecord.Review(made.id(), "DISAGREE",
                            "(on the draft it came from) " + r.reason(), r.reviewer(), r.at()), key);
                }
            }
            return Optional.empty();
        }
        return write(withReview(draft, who, r.reason()), project,
                who + " disagreed with the checker's " + outcome + ": " + r.reason(), key);
    }

    static Draft draft(DecisionRecord.Entry e) {
        String text = e.decision() == null ? "" : e.decision();
        String correction = null;
        int c = text.indexOf(DraftChecker.CORRECTION);
        if (c >= 0) {
            correction = text.substring(c + DraftChecker.CORRECTION.length()).strip();
            text = text.substring(0, c);
        }
        int brace = text.indexOf('{');
        JsonNode j = MAPPER.createObjectNode();
        if (brace >= 0) {
            try {
                j = MAPPER.readTree(text.substring(brace));
            } catch (Exception ignored) {
                // a draft recorded as prose: its title is all there is
            }
        }
        return new Draft(j.path("title").asText(e.on()), j.path("observed").asText(""),
                j.hasNonNull("suspected_cause") ? j.get("suspected_cause").asText() : null,
                j.path("tier").asText(""), j.hasNonNull("definition_of_done") ? j.get("definition_of_done").asText() : null,
                correction);
    }

    /** The tier a draft names ("T1 correctness bug"); a missing or unknown one files under T4, missing capability. */
    static int tier(String named) {
        Matcher m = TIER.matcher(named == null ? "" : named);
        if (m.find()) {
            int t = Integer.parseInt(m.group(1));
            if (t >= 1 && t <= 6) return t;
        }
        return 4;
    }

    private static String today() {
        return LocalDate.now().toString();
    }
}
