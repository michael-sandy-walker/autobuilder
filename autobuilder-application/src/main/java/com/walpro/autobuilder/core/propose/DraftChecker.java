package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.core.decisions.DecisionRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.walpro.autobuilder.investigate.LogInvestigator;
import com.walpro.autobuilder.investigate.ProjectTree;
/**
 * T4-FA: Autobuilder judges a draft of its own -- a ticket, a change to one, a closure -- before it acts on it.
 * The draft is checked by reading: {@link LogInvestigator} probes the run's logs, the project's files and the
 * project's recorded decisions, and answers KEEP, CORRECT or DROP with the lines it rests on.
 *
 * <p>Two rules from the measurement (T4-EZ, 2026-11-18), both held here and not left to the prompt alone:
 * <ul>
 *   <li><b>A cited fact must be in the source it names.</b> Every quoted line is looked up in its source, and every
 *   claim that a source does NOT say something is looked up too, before the outcome is accepted. What does not hold
 *   goes back to the model with what the source does say. An outcome that still does not hold after that is
 *   {@link Outcome#UNCHECKED}: the draft is not dropped on a reason nobody could verify.</li>
 *   <li><b>The yardstick result outranks the loop's own log.</b> When the run's final result was judged from outside
 *   (a check the loop never saw), that result is given as a fixed fact; the loop's own record of success is what
 *   the loop believed, not what was so.</li>
 * </ul>
 *
 * <p>Whether a behaviour is a fault or the intended design is decided by the recorded decisions, not by the model's
 * opinion. A draft that asks to change a recorded decision is kept with that decision named -- it is a decision to
 * take, not a fault to dismiss.
 */
@Slf4j
@Component
public class DraftChecker {

    public static final int PROBES = 16;
    static final int MAX_OBJECTIONS = 2;
    /** A quote shorter than this (after normalising) is too short to look up meaningfully and is not checked. */
    static final int MIN_CHECKED_CHARS = 8;

    public enum Outcome { KEEP, CORRECT, DROP, UNCHECKED }

    /** A line the outcome cites: the source it names, the text, and whether the source holds it (and where). */
    public record Citation(String source, String text, boolean holds, int line) {
    }

    public record Result(Outcome outcome, String reason, List<Citation> restsOn, List<Citation> notIn,
                          String corrected, List<String> objections, LogInvestigator.Investigation investigation) {
        /** Kept means acted on: KEEP, CORRECT, and UNCHECKED (nothing verifiable spoke against the draft). */
        public boolean kept() {
            return outcome != Outcome.DROP;
        }
    }

    /**
     * What the draft is checked against.
     *
     * @param sources        each readable source by name (the run's logs, the run's summary, the recorded decisions)
     * @param projectRoot    the project's files as they are now; null when there are none
     * @param decisionsName  the name in {@code sources} of the project's recorded decisions; null when there are none
     * @param yardstickResult the run's final result as judged from outside the loop; null when none was recorded
     */
    public record Sources(Map<String, List<String>> sources, Path projectRoot, String decisionsName,
                          String yardstickResult) {
    }

    private final LogInvestigator investigator;

    @Autowired
    public DraftChecker(LogInvestigator investigator) {
        this.investigator = investigator;
    }

    public Result check(String draft, Sources in, String cycleId) {
        String question = question(draft, in);
        List<String> objections = new ArrayList<>();
        LogInvestigator.Investigation inv = investigator.investigate(question, in.sources(), in.projectRoot(), PROBES,
                cycleId, answer -> {
                    String objection = objection(parse(answer), in);
                    if (objection != null) objections.add(objection);
                    return objection;
                }, MAX_OBJECTIONS);
        if (!inv.answered()) {
            return new Result(Outcome.UNCHECKED, "no answer came back", List.of(), List.of(), null, objections, inv);
        }
        Parsed p = parse(inv.answer());
        List<Citation> restsOn = p.restsOn.stream().map(c -> look(c, in)).toList();
        List<Citation> notIn = p.notIn.stream().map(c -> look(c, in)).toList();
        Outcome outcome = p.outcome;
        if (outcome == null || objection(p, in) != null) {
            log.info("T4-FA: draft check left UNCHECKED -- {}", outcome == null ? "no outcome" : objection(p, in));
            outcome = Outcome.UNCHECKED;
        }
        return new Result(outcome, p.reason, restsOn, notIn, p.corrected, objections, inv);
    }

    /** What one check recorded: the checker's result and the entry it left in the record. */
    public record Checked(Result result, DecisionRecord.Entry entry) {
    }

    /** The head of a recorded draft entry's decision text; the draft (JSON) follows it. */
    public static final String KEPT = "kept as a proposal:\n";
    /** Where the checker's correction starts in a recorded draft entry's decision text. */
    public static final String CORRECTION = "\n\nthe checker's correction:\n";

    /**
     * T4-FB: checks the draft and records the decision -- exactly one entry. The checker annotates and does not drop
     * (T4-FA, 2026-11-21: measured not fit to drop on its own): the draft is kept as a proposal, with the checker's
     * outcome, correction, citations and objections beside it for the review.
     *
     * @param on       what the draft is about, as a reader of the record should see it (its title)
     * @param tickets  the roadmap tickets the draft concerns, by id; empty when it names none
     * @param draft    the draft as the checker reads it
     * @param recorded the draft as the record keeps it (all its fields); the checker's text when null
     */
    public Checked checkAndRecord(String on, List<String> tickets, String draft, String recorded, Sources in,
                                  String cycleId, DecisionRecord record, DecisionRecord.Run run) {
        Result v = check(draft, in, cycleId);
        var read = new ArrayList<DecisionRecord.Read>();
        v.restsOn().forEach(c -> read.add(new DecisionRecord.Read(
                c.source(), c.line(), c.text(), c.holds())));
        // a claim of absence holds when its source exists and does not have the words
        v.notIn().forEach(c -> read.add(new DecisionRecord.Read(
                c.source(), c.line(), "NOT IN: " + c.text(), c.line() != UNKNOWN_SOURCE && !c.holds())));
        String kept = KEPT + (recorded == null ? draft : recorded).strip()
                + (v.outcome() == Outcome.CORRECT && v.corrected() != null ? CORRECTION + v.corrected() : "");
        DecisionRecord.Entry e = record.append(run, DecisionRecord.Kind.DRAFT_CHECKED, on, tickets, kept,
                v.reason(), read, new DecisionRecord.Check(v.outcome().name(), v.objections()), null);
        return new Checked(v, e);
    }

    static String question(String draft, Sources in) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                A draft below says that Autobuilder's OWN code misbehaved during one run (Autobuilder evolves software \
                projects with language models; the logs are its logs, the project files are the project it worked on).
                Check the draft before anything is done with it.
                """);
        if (in.decisionsName() != null) {
            sb.append(in.decisionsName()).append(" holds the project's RECORDED DECISIONS (its tickets and the rules ")
                    .append("they fixed) as they stood at the time.\n");
        }
        sb.append("\n");
        if (in.yardstickResult() != null && !in.yardstickResult().isBlank()) {
            sb.append("""
                    FIXED FACT -- the yardstick result. After the run, the operator judged the project's final files with \
                    a check the loop never saw; its tests are kept outside the project, so you will not find them in \
                    the files or the logs. Its result:
                    """).append(in.yardstickResult().strip()).append("\n")
                    .append("""
                    Where the run's own logs say otherwise (the loop concluded it was done, its own tests passed), the \
                    yardstick result stands and the logs show what the loop believed. Never drop a draft because the \
                    loop's own log reports success against this result: that disagreement is what needs explaining.

                    """);
        } else {
            sb.append("No yardstick result was recorded for this run.\n\n");
        }
        sb.append("""
                Decide one of:
                KEEP -- (a) the misbehaviour happened as described (check what came before what, a status, a count, \
                what a file or test really contains -- in the logs and files, not in the draft) and (b) it is a fault: \
                it contradicts a recorded decision, or its effect was wrong given the facts and no recorded decision \
                makes it intended. If a ticket already covers it, KEEP and name it. Also KEEP a draft that asks to CHANGE a recorded decision when the run shows a \
                reason to: name the decision it would change.
                CORRECT -- the fault is real but the draft gets a fact or its cause wrong: give the corrected draft.
                DROP -- the misbehaviour did not happen as described, or a recorded decision made it so on purpose and \
                the run does not show that decision's own premise failing.
                Whether it is a fault or the design is decided by the recorded decisions, not by your opinion.

                DRAFT:
                """).append(draft.strip()).append("\n\n");
        sb.append("""
                Your #Answer must have exactly this form:
                OUTCOME: KEEP or CORRECT or DROP
                RESTS ON:
                - <source name or project file path> <line number>: "<the line's words, copied exactly>"
                NOT IN:
                - <source name or project file path>: "<words the draft relies on that this source does not contain>"
                REASON: <why, in a few sentences>
                CORRECTED: <the corrected draft; only for CORRECT>
                Every quote is looked up in the source you name; a quote that is not there, or words you say are \
                missing that are there, is sent back to you. Leave NOT IN empty when you claim nothing is missing.""");
        return sb.toString();
    }

    // --- parsing ---------------------------------------------------------------------------------------------

    record Parsed(Outcome outcome, List<Citation> restsOn, List<Citation> notIn, String reason, String corrected) {
    }

    private static final Pattern OUTCOME_LINE = Pattern.compile("OUTCOME\\s*:\\s*\\**\\s*(KEEP|CORRECT|DROP)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LEADING = Pattern.compile("^\\W*(KEEP|CORRECT|DROP)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECTION = Pattern.compile(
            "^\\s*\\**\\s*(RESTS ON|NOT IN|REASON|CORRECTED)\\s*\\**\\s*:\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    /** {@code - <source> [line]: "<text>"}; the source is the first token, a line number may follow. */
    /**
     * An item that says the section is empty ("- (none)", "- None.", "- n/a"). Read as a citation it named a source
     * "(none" whose absence claim could not be checked; two objections later the verdict was recorded UNCHECKED --
     * 7 of the 20 UNCHECKED drafts in the records up to 2026-11-26.
     */
    private static final Pattern EMPTY_ITEM = Pattern.compile(
            "^\\s*[-*]?\\s*[(\\[]?\\s*(none|nothing|n/?a|empty)\\s*[)\\]]?\\s*\\.?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ITEM = Pattern.compile(
            "^\\s*[-*]\\s*`?([^\\s:`]+)`?(?:\\s*[: ]\\s*(?:lines?\\s*)?(\\d+)(?:\\s*[-\\u2013]\\s*\\d+)?)?\\s*:?\\s*(.+)$",
            Pattern.CASE_INSENSITIVE);

    static Parsed parse(String answer) {
        Outcome outcome = null;
        Matcher v = OUTCOME_LINE.matcher(answer);
        if (v.find()) {
            outcome = Outcome.valueOf(v.group(1).toUpperCase(Locale.ROOT));
        } else {
            Matcher l = LEADING.matcher(answer);
            if (l.find()) outcome = Outcome.valueOf(l.group(1).toUpperCase(Locale.ROOT));
        }
        List<Citation> restsOn = new ArrayList<>();
        List<Citation> notIn = new ArrayList<>();
        StringBuilder reason = new StringBuilder();
        StringBuilder corrected = new StringBuilder();
        String section = null;
        for (String line : answer.split("\n")) {
            Matcher s = SECTION.matcher(line);
            if (s.matches()) {
                section = s.group(1).toUpperCase(Locale.ROOT);
                line = s.group(2);
                if (line.isBlank()) continue;
            }
            if (section == null) continue;
            switch (section) {
                case "RESTS ON", "NOT IN" -> {
                    if (EMPTY_ITEM.matcher(line).matches()) continue;
                    Matcher item = ITEM.matcher(line);
                    if (!item.matches()) continue;
                    String text = quoted(item.group(3));
                    if (text == null) continue;
                    int at = item.group(2) == null ? 0 : Integer.parseInt(item.group(2));
                    // several quotes in one item ("a", "b") are several citations
                    for (String one : text.split("\"\\s*,\\s*\"")) {
                        (section.equals("RESTS ON") ? restsOn : notIn).add(new Citation(item.group(1), one, false, at));
                    }
                }
                case "REASON" -> reason.append(line.strip()).append(' ');
                case "CORRECTED" -> corrected.append(line).append('\n');
                default -> { }
            }
        }
        return new Parsed(outcome, restsOn, notIn, reason.toString().strip(),
                corrected.isEmpty() ? null : corrected.toString().strip());
    }

    /** The quoted words of an item: inside the outermost quotes, or the whole rest when it is not quoted. */
    private static String quoted(String rest) {
        String r = rest.strip();
        int a = indexOfAny(r, "\"“`");
        int b = Math.max(Math.max(r.lastIndexOf('"'), r.lastIndexOf('”')), r.lastIndexOf('`'));
        if (a >= 0 && b > a) return r.substring(a + 1, b);
        return r.isEmpty() ? null : r;
    }

    private static int indexOfAny(String s, String chars) {
        int best = -1;
        for (char c : chars.toCharArray()) {
            int i = s.indexOf(c);
            if (i >= 0 && (best < 0 || i < best)) best = i;
        }
        return best;
    }

    // --- the citation check ----------------------------------------------------------------------------------

    /** What does not hold in the answer, said so the model can correct it; null when everything holds. */
    static String objection(Parsed p, Sources in) {
        if (p.outcome == null) {
            return "Your answer has no outcome. Begin it with OUTCOME: KEEP, OUTCOME: CORRECT or OUTCOME: DROP.";
        }
        List<String> wrong = new ArrayList<>();
        if (p.restsOn.isEmpty()) {
            wrong.add("RESTS ON is empty: name at least one line, copied exactly, that your outcome rests on.");
        }
        if (p.outcome == Outcome.CORRECT && (p.corrected == null || p.corrected.isBlank())) {
            wrong.add("A CORRECT outcome needs the corrected draft after CORRECTED:.");
        }
        for (Citation c : p.restsOn) {
            Lines src = source(c.source(), in);
            if (src == null) {
                wrong.add("There is no source named " + c.source() + ". The sources are: "
                        + String.join(", ", in.sources().keySet()) + ", and the project's files by path.");
            } else if (checkable(c.text()) && src.find(c.text()) < 0) {
                wrong.add("\"" + cut(c.text()) + "\" is not in " + c.source() + ". Quote only what a probe showed you, "
                        + "word for word; probe again if you need the line.");
            }
        }
        for (Citation c : p.notIn) {
            Lines src = source(c.source(), in);
            if (src == null) {
                // a claim of absence about a source that does not exist was never checked (measured 2026-11-21)
                wrong.add("There is no source named " + c.source() + ", so \"" + cut(c.text()) + "\" cannot be "
                        + "missing from it. The sources are: " + String.join(", ", in.sources().keySet())
                        + ", and the project's files by path.");
                continue;
            }
            if (!checkable(c.text())) continue;
            int at = src.find(c.text());
            if (at >= 0) {
                wrong.add("You say " + c.source() + " does not contain \"" + cut(c.text()) + "\", but it does, at line "
                        + at + ": " + cut(src.lines.get(at - 1).strip()) + "\nReconsider your outcome with that line.");
                continue;
            }
            // true of the source named, but a DROP resting on it may still be wrong: the words are in another of the
            // run's own sources (not the decisions -- words there say nothing about what the run did)
            if (p.outcome != Outcome.DROP) continue;
            for (var other : in.sources().entrySet()) {
                if (other.getKey().equals(c.source()) || other.getKey().equals(in.decisionsName())) continue;
                Lines o = new Lines(other.getValue());
                int there = o.find(c.text());
                if (there >= 0) {
                    wrong.add("\"" + cut(c.text()) + "\" is not in " + c.source() + ", but it is in " + other.getKey()
                            + " at line " + there + ": " + cut(o.lines.get(there - 1).strip())
                            + "\nReconsider your outcome with that line.");
                    break;
                }
            }
        }
        return wrong.isEmpty() ? null : String.join("\n", wrong);
    }

    /** The line of a citation whose source does not exist. */
    static final int UNKNOWN_SOURCE = -1;

    private static Citation look(Citation c, Sources in) {
        Lines src = source(c.source(), in);
        if (src == null) return new Citation(c.source(), c.text(), false, UNKNOWN_SOURCE);
        int at = checkable(c.text()) ? src.find(c.text()) : c.line();
        return new Citation(c.source(), c.text(), at >= 0, at >= 0 ? at : c.line());
    }

    static boolean checkable(String text) {
        return Lines.normal(text).length() >= MIN_CHECKED_CHARS;
    }

    static Lines source(String name, Sources in) {
        List<String> lines = in.sources().get(name);
        if (lines != null) return new Lines(lines);
        if (in.projectRoot() == null || !Files.isDirectory(in.projectRoot())) return null;
        ProjectTree tree = new ProjectTree(in.projectRoot());
        String rel = name.replace('\\', '/');
        List<String> read = tree.lines(rel);
        if (read != null) return new Lines(read);
        // a path cited without its leading directories: the one file whose path ends with it
        List<Path> ending = tree.files().stream()
                .filter(f -> ("/" + f.toString().replace('\\', '/')).endsWith("/" + rel)).toList();
        return ending.size() == 1 ? new Lines(tree.lines(ending.get(0).toString())) : null;
    }

    private static String cut(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200) + " ...";
    }

    /**
     * A source's lines, searched as normalised text: case, whitespace, quoting and markup differences do not count,
     * a quote may run across lines, and an elision ({@code ...}) splits a quote into parts found in order.
     */
    static final class Lines {
        final List<String> lines;
        private String joined;
        private int[] starts;

        Lines(List<String> lines) {
            this.lines = lines;
        }

        static String normal(String s) {
            return s.toLowerCase(Locale.ROOT)
                    .replaceAll("[\\u2018\\u2019\\u201c\\u201d\"'`*\\\\]", "")
                    .replaceAll("[\\u2013\\u2014]", "-")
                    .replaceAll("\\s+", " ")
                    .strip();
        }

        /** The 1-based line where the text starts, or -1 when the source does not hold it. */
        int find(String text) {
            if (joined == null) {
                StringBuilder sb = new StringBuilder();
                starts = new int[lines.size()];
                for (int i = 0; i < lines.size(); i++) {
                    starts[i] = sb.length();
                    sb.append(normal(lines.get(i))).append(' ');
                }
                joined = sb.toString();
            }
            int from = 0;
            int first = -1;
            for (String part : text.split("\\.\\.\\.|\\u2026")) {
                String n = normal(part);
                if (n.isEmpty()) continue;
                int at = joined.indexOf(n, from);
                if (at < 0) return -1;
                if (first < 0) first = at;
                from = at + n.length();
            }
            if (first < 0) return -1;
            int line = java.util.Arrays.binarySearch(starts, first);
            return (line >= 0 ? line : -line - 2) + 1;
        }
    }
}
