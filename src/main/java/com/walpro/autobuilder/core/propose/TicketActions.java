package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.investigate.DraftChecker;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
 * it makes the roadmap work after all. Each review is followed once.
 *
 * <p>Every write leaves exactly one entry in Autobuilder's own record (beside the roadmap), naming the ticket and the
 * decision it follows from. Nothing is removed from the roadmap: a retraction changes the marker and says why.
 */
@Slf4j
public final class TicketActions {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern TIER = Pattern.compile("T(\\d)");
    private static final String BY = "Autobuilder";

    private final RoadmapWriter roadmap;
    private final DecisionRecord own;

    public TicketActions(RoadmapWriter roadmap, DecisionRecord own) {
        this.roadmap = roadmap;
        this.own = own;
    }

    /** What a draft asks for, as recorded in its entry. */
    record Draft(String title, String observed, String cause, String tier, String dod, String correction) {
    }

    /** Acts on one checked draft; returns the entry of the write, empty when the draft stays a proposal. */
    public Optional<DecisionRecord.Entry> act(DecisionRecord.Entry checked, String project) {
        String outcome = checked.checker() == null ? null : checked.checker().outcome();
        if (!"KEEP".equals(outcome) && !"CORRECT".equals(outcome)) return Optional.empty();
        return write(checked, project, "the checker " + outcome + ": " + checked.why(), null);
    }

    /**
     * @param reviewKey the review that made this write, when one did: it becomes the entry's {@code follows} (so it is
     *                  followed once) and the draft its {@code revises}; null when the checker's outcome made it
     */
    private Optional<DecisionRecord.Entry> write(DecisionRecord.Entry checked, String project, String why,
                                                 String reviewKey) {
        String follows = reviewKey != null ? reviewKey : checked.id();
        String revises = reviewKey != null ? checked.id() : null;
        Draft d = draft(checked);
        String source = "the " + project + " run started " + checked.run().started()
                + (checked.run().archive() == null ? "" : " (archive " + checked.run().archive() + ")")
                + ", decision `" + checked.id() + "`";
        String named = checked.tickets().isEmpty() ? null : checked.tickets().get(0);
        Optional<RoadmapWriter.Ticket> ticket = named == null ? Optional.empty() : roadmap.find(named);
        if (ticket.isPresent() && ticket.get().live()) {
            String note = "**" + today() + ", " + BY + " (" + source + "): observed again.** " + d.observed()
                    + (d.cause() == null ? "" : " -- Suspected cause: " + d.cause())
                    + (d.correction() == null ? "" : " -- The checker's correction: " + d.correction());
            roadmap.append(named, note);
            log.info("T4-EZ: appended the run's evidence to {}", named);
            return Optional.of(own.append(checked.run(), DecisionRecord.Kind.TICKET_CHANGED, named + ": " + d.title(),
                    List.of(named), "appended the run's evidence to " + named, why, List.of(), null, revises,
                    follows));
        }
        int tier = tier(d.tier());
        List<String> body = new ArrayList<>();
        body.add("**Observed:** " + d.observed());
        if (d.cause() != null) body.add("**Suspected cause:** " + d.cause());
        if (d.correction() != null) body.add("**The checker's correction:** " + d.correction());
        if (named != null) body.add("**A recurrence of " + named + "**, which is closed: read it before working on this.");
        if (reviewKey != null) body.add("**Filed after all, on the review:** " + why);
        body.add("**DoD (as drafted, to be sharpened before it is built):** " + (d.dod() == null ? "to be stated" : d.dod()));
        body.add("**How it came about:** drafted by " + BY + " from " + source + " (T4-FC), checked by reading the run "
                + "(T4-FA: " + checked.checker().outcome() + "), filed under T4-EZ; reviewed after the fact (M-H), "
                + "not before.");
        String reviewed = reviewKey != null ? "filed on a review" : "not yet reviewed";
        String id = roadmap.create(tier, d.title(), "", "filed " + today() + " by " + BY + " from " + source
                + "; " + reviewed, body, d.title() + "; filed " + today() + " by " + BY + ", " + reviewed);
        log.info("T4-EZ: created {} -- {}", id, d.title());
        List<String> tickets = named == null ? List.of(id) : List.of(id, named);
        return Optional.of(own.append(checked.run(), DecisionRecord.Kind.TICKET_CREATED, id + ": " + d.title(),
                tickets, "created " + id + (named == null ? "" : " (a recurrence of " + named + ")"), why,
                List.of(), null, revises, follows));
    }

    /**
     * Follows every review not yet followed: those beside Autobuilder's own record, and those beside the given
     * project's record (its checked drafts). Returns the entries written.
     */
    public List<DecisionRecord.Entry> followReviews(DecisionRecord projectRecord, String project) {
        List<DecisionRecord.Entry> written = new ArrayList<>();
        Set<String> followed = new HashSet<>();
        for (DecisionRecord.Entry e : own.entries()) if (e.follows() != null) followed.add(e.follows());
        List<DecisionRecord.Entry> mine = own.entries();
        for (DecisionRecord.Review r : own.reviews()) {
            String key = key(r);
            if (followed.contains(key)) continue;
            mine.stream().filter(e -> e.id().equals(r.decision())).findFirst()
                    .flatMap(e -> followOwn(e, r, key)).ifPresent(written::add);
            followed.add(key);
        }
        if (projectRecord != null) {
            List<DecisionRecord.Entry> drafts = projectRecord.entries();
            for (DecisionRecord.Review r : projectRecord.reviews()) {
                String key = key(r);
                if (followed.contains(key)) continue;
                drafts.stream().filter(e -> e.id().equals(r.decision()) && e.kind() == DecisionRecord.Kind.DRAFT_CHECKED)
                        .findFirst().flatMap(e -> followDraft(e, r, key, project)).ifPresent(written::add);
                followed.add(key);
            }
        }
        return written;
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
            return Optional.of(own.append(null, DecisionRecord.Kind.TICKET_RETRACTED, id, List.of(id),
                    "retracted " + id + " (marker [r])", who + " disagreed: " + reason, List.of(), null, e.id(), key));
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

    private Optional<DecisionRecord.Entry> followDraft(DecisionRecord.Entry draft, DecisionRecord.Review r, String key,
                                                       String project) {
        String outcome = draft.checker() == null ? "" : draft.checker().outcome();
        boolean actedOn = outcome.equals("KEEP") || outcome.equals("CORRECT");
        String who = "the review by " + r.reviewer();
        if (!"DISAGREE".equals(r.assessment())) return Optional.empty();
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
        return write(draft, project, who + " disagreed with the checker's " + outcome + ": " + r.reason(), key);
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
