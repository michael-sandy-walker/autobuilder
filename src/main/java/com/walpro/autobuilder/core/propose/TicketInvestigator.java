package com.walpro.autobuilder.core.propose;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.walpro.autobuilder.investigate.LogInvestigator;
import com.walpro.autobuilder.investigate.ProjectTree;
/**
 * T4-FE: before a draft becomes a roadmap ticket, it is investigated the way a session investigates a finding before
 * filing it -- the area's tickets and recorded lessons read, the cause verified in Autobuilder's OWN code, the fix
 * direction and the instrument stated. A ticket is written from what was looked up, not from the drafter's guess.
 *
 * <ol>
 *   <li><b>Structural first:</b> the roadmap's ticket BODIES are searched for the draft's own evidence (identifiers,
 *   quoted fragments); the tickets that mention it are offered as candidates.</li>
 *   <li><b>Reading:</b> {@link LogInvestigator} probes the run's logs, the digest, the roadmap's full text, the memory
 *   index and Autobuilder's source tree, and answers in a fixed form.</li>
 *   <li><b>Checked before it is taken:</b> every source path exists in the source tree, every quote is in the source it
 *   names ({@link DraftChecker}'s lookup), every ticket id is in the roadmap -- a live one to append to, a closed one
 *   for a recurrence -- and no field is empty. What does not hold goes back to the model; what still does not hold is
 *   {@link Outcome#PROPOSAL}: the draft stays a proposal and nothing is filed.</li>
 * </ol>
 */
@Slf4j
@Component
public class TicketInvestigator {

    public static final int PROBES = 20;
    static final int MAX_OBJECTIONS = 2;
    static final int CANDIDATES = 6;

    public enum Outcome { FILE, APPEND, RECURRENCE, PROPOSAL }

    /** A ticket the roadmap holds: id, status marker, title, and its whole text. */
    public record Ticket(String id, char marker, String title, String text) {
        public boolean live() {
            return marker == ' ' || marker == '~';
        }

        /**
         * Still the owner of its fault: open, in progress or deferred -- evidence is appended to it. A deferred ticket
         * set its fault aside without fixing it, so the fault seen again is not a recurrence (field, 2026-11-22: deferred
         * T2-FF was taken for closed and a duplicate filed). Only a closed one -- built, declined, obsoleted, subsumed,
         * retracted -- can recur.
         */
        public boolean owns() {
            return live() || marker == '>';
        }
    }

    /** A candidate the body search found, with the draft's tokens its text holds. */
    public record Candidate(Ticket ticket, List<String> matched) {
    }

    /** What the investigation established; for PROPOSAL only {@code reason} says why nothing is filed. */
    public record Findings(Outcome outcome, String ticket, String title, List<String> where, String cause,
                           List<DraftChecker.Citation> restsOn, String related, String decisions, String fix,
                           String instrument, String dod, String reason, List<String> objections,
                           List<Candidate> candidates, LogInvestigator.Investigation investigation) {
    }

    /** What the investigation reads: the run's sources by name, Autobuilder's source tree, its roadmap. */
    public record Sources(Map<String, List<String>> run, Path sourceTree, Path roadmap, Path memoryIndex) {
    }

    private final LogInvestigator investigator;

    @Autowired
    public TicketInvestigator(LogInvestigator investigator) {
        this.investigator = investigator;
    }

    public Findings investigate(String draft, Sources in) {
        List<String> roadmapLines = read(in.roadmap());
        List<Ticket> tickets = tickets(roadmapLines);
        List<Candidate> candidates = search(draft, tickets);
        Map<String, List<String>> sources = new LinkedHashMap<>(in.run());
        sources.put("roadmap.md", roadmapLines);
        List<String> memory = read(in.memoryIndex());
        if (!memory.isEmpty()) sources.put("MEMORY.md", memory);
        DraftChecker.Sources lookup = new DraftChecker.Sources(sources, in.sourceTree(), "roadmap.md", null);
        Map<String, Ticket> byId = new HashMap<>();
        tickets.forEach(t -> byId.put(t.id(), t));
        List<String> objections = new ArrayList<>();
        LogInvestigator.Investigation inv = investigator.investigate(question(draft, candidates, sources.keySet()),
                sources, in.sourceTree(), PROBES, null, answer -> {
                    String o = objection(parse(answer), lookup, byId);
                    if (o != null) objections.add(o);
                    return o;
                }, MAX_OBJECTIONS);
        if (!inv.answered()) return proposal("no answer came back", objections, candidates, inv);
        Parsed p = parse(inv.answer());
        String still = objection(p, lookup, byId);
        if (p.outcome == Outcome.PROPOSAL) {
            return proposal(p.reason == null ? "the investigation could not establish where and why" : p.reason,
                    objections, candidates, inv);
        }
        if (still != null) {
            log.info("T4-FE: investigation left the draft a proposal -- {}", still);
            return proposal("what the investigation cited does not hold: " + still, objections, candidates, inv);
        }
        List<DraftChecker.Citation> rests = p.restsOn.stream().map(c -> {
            DraftChecker.Lines src = DraftChecker.source(c.source(), lookup);
            int at = src == null ? -1 : src.find(c.text());
            return new DraftChecker.Citation(c.source(), c.text(), at >= 0, at);
        }).toList();
        return new Findings(p.outcome, p.ticket, p.title, p.where, p.cause, rests, p.related, p.decisions, p.fix,
                p.instrument, p.dod, null, objections, candidates, inv);
    }

    private static Findings proposal(String reason, List<String> objections, List<Candidate> candidates,
                                     LogInvestigator.Investigation inv) {
        return new Findings(Outcome.PROPOSAL, null, null, List.of(), null, List.of(), null, null, null, null, null,
                reason, objections, candidates, inv);
    }

    // --- the roadmap: tickets and the body search ------------------------------------------------------------

    private static final Pattern HEADER = Pattern.compile("^- \\[(.)\\] \\*\\*(T\\d-[A-Z0-9-]+?)(?::|\\s)\\s*(.*?)\\*\\*.*$");

    static List<Ticket> tickets(List<String> lines) {
        List<Ticket> out = new ArrayList<>();
        String id = null;
        char marker = ' ';
        String title = null;
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            Matcher m = HEADER.matcher(line);
            if (m.matches()) {
                if (id != null) out.add(new Ticket(id, marker, title, text.toString()));
                id = m.group(2);
                marker = m.group(1).charAt(0);
                title = m.group(3);
                text = new StringBuilder(line).append('\n');
            } else if (id != null && (line.startsWith("  ") || line.isBlank())) {
                text.append(line).append('\n');
            } else if (id != null) {
                out.add(new Ticket(id, marker, title, text.toString()));
                id = null;
            }
        }
        if (id != null) out.add(new Ticket(id, marker, title, text.toString()));
        return out;
    }

    private static final Pattern IDENTIFIER = Pattern.compile("\\b[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]*)+\\b");
    private static final Pattern FILE = Pattern.compile("\\b[\\w-]+\\.(?:java|kt|xml|yml|yaml|json|py|sh|md)\\b");

    /**
     * The draft's own evidence: identifiers, file names, and every run of four words -- so an error line the draft
     * quotes without quotation marks ("Parameter 0 of constructor ...") is evidence too.
     */
    static Set<String> tokens(String draft) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = IDENTIFIER.matcher(draft);
        while (m.find()) out.add(m.group());
        m = FILE.matcher(draft);
        while (m.find()) out.add(m.group());
        String[] words = draft.toLowerCase(Locale.ROOT).split("[^a-z0-9]+");
        List<String> w = new ArrayList<>();
        for (String x : words) if (!x.isEmpty()) w.add(x);
        for (int i = 0; i + 4 <= w.size(); i++) out.add(String.join(" ", w.subList(i, i + 4)));
        return out;
    }

    /**
     * Tickets whose text holds the draft's evidence, ranked by how rare the evidence they hold is (a token in many
     * tickets counts little, one in a third of them or more not at all). No hard cap on a token's frequency: on the
     * project's main toy case its class names are in dozens of tickets, and only their combination with the rarer
     * error words points at the one ticket (measured 2026-11-22: the cap at 25 dropped the evidence that named T3-CA).
     */
    static List<Candidate> search(String draft, List<Ticket> tickets) {
        Set<String> tokens = tokens(draft);
        List<String> lower = tickets.stream()
                .map(t -> t.text().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ")).toList();
        int n = tickets.size();
        Map<String, Integer> df = new HashMap<>();
        Map<String, String> norm = new HashMap<>();
        for (String tok : tokens) {
            String l = " " + tok.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip() + " ";
            norm.put(tok, l);
            df.put(tok, (int) lower.stream().filter(x -> (" " + x + " ").contains(l)).count());
        }
        record Scored(Candidate c, double score) {
        }
        List<Scored> scored = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            List<String> matched = new ArrayList<>();
            double score = 0;
            String text = " " + lower.get(i) + " ";
            for (String tok : tokens) {
                int d = df.get(tok);
                if (d == 0 || d * 3 > n) continue;
                if (text.contains(norm.get(tok))) {
                    matched.add(tok);
                    score += Math.log((n + 1.0) / d);
                }
            }
            if (!matched.isEmpty()) scored.add(new Scored(new Candidate(tickets.get(i), matched), score));
        }
        scored.sort((a, b) -> Double.compare(b.score(), a.score()));
        return scored.stream().limit(CANDIDATES).map(Scored::c).toList();
    }

    // --- the question and its answer ---------------------------------------------------------------------------

    static String question(String draft, List<Candidate> candidates, Set<String> sources) {
        StringBuilder sb = new StringBuilder("""
                A draft ticket below says that Autobuilder's OWN code misbehaved in one run (Autobuilder evolves software \
                projects with language models). Before it is filed on Autobuilder's roadmap, investigate it as a \
                developer of Autobuilder would: find where in Autobuilder's code the behaviour comes from, verify the \
                cause there, read the tickets of that area and the decisions they recorded, and say how a fix would be \
                proven.

                Your sources: the run's logs and digest.txt (what happened); project-files.txt (the paths of the files \
                the run left in the project it worked on -- what exists there, and what sits beside what); roadmap.md \
                (Autobuilder's tickets with their full text: what was built, decided, closed, and why -- about earlier \
                runs, not this one); MEMORY.md (the index of the project's recorded lessons); and the files you probe, \
                which here are AUTOBUILDER'S OWN SOURCE CODE.
                """);
        sb.append("\nThe sources by name: ").append(String.join(", ", sources)).append(".\n");
        if (!candidates.isEmpty()) {
            sb.append("\nTickets whose text mentions the draft's evidence (found by search; read the ones that matter):\n");
            for (Candidate c : candidates) {
                sb.append("  ").append(c.ticket().id()).append(" [").append(status(c.ticket().marker())).append("] ")
                        .append(cut(c.ticket().title(), 140)).append(" -- mentions ").append(String.join(", ", c.matched()))
                        .append('\n');
            }
        }
        sb.append("\nDRAFT:\n").append(draft.strip()).append("\n\n");
        sb.append("""
                Your #Answer must have exactly this form:
                OUTCOME: FILE (a new ticket) or APPEND <id of an open, in-progress or deferred ticket that already covers \
                it> or RECURRENCE <id of a closed ticket -- built, declined, obsoleted, subsumed, retracted -- whose fault \
                came back> or PROPOSAL (you could not establish where and why)
                TITLE: <the fault as you verified it, one line>
                WHERE: <Autobuilder source paths, comma separated, as the files probe shows them>
                CAUSE: <the cause in Autobuilder's code, as you verified it>
                RESTS ON:
                - <source name or source path> <line number>: "<the line's words, copied exactly>"
                RELATED: <ticket ids with what each has to do with this, separated by ;>
                DECISIONS: <the recorded decisions or lessons that govern this behaviour, by ticket id or memory file>
                FIX: <the direction of a fix>
                INSTRUMENT: <what proves the fix -- a replay, a test, a run -- and what it must show>
                DOD: <the measurable condition under which the ticket is done>
                REASON: <only for PROPOSAL: what you could not establish>
                Every quote, path and ticket id is looked up; what does not hold is sent back to you.""");
        return sb.toString();
    }

    record Parsed(Outcome outcome, String ticket, String title, List<String> where, String cause,
                  List<DraftChecker.Citation> restsOn, String related, String decisions, String fix,
                  String instrument, String dod, String reason) {
    }

    private static final Pattern OUTCOME = Pattern.compile("OUTCOME\\s*:\\s*\\**\\s*(FILE|APPEND|RECURRENCE|PROPOSAL)\\b\\s*`?(T\\d-[A-Z0-9-]+)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FIELD = Pattern.compile(
            "^\\s*\\**\\s*(TITLE|WHERE|CAUSE|RESTS ON|RELATED|DECISIONS|FIX|INSTRUMENT|DOD|REASON|OUTCOME)\\s*\\**\\s*:\\s*(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ITEM = Pattern.compile(
            "^\\s*[-*]\\s*`?([^\\s:`]+)`?(?:\\s*[: ]\\s*(?:lines?\\s*)?(\\d+)(?:\\s*[-\\u2013]\\s*\\d+)?)?\\s*:?\\s*(.+)$");

    static Parsed parse(String answer) {
        Outcome outcome = null;
        String ticket = null;
        Matcher o = OUTCOME.matcher(answer);
        if (o.find()) {
            outcome = Outcome.valueOf(o.group(1).toUpperCase(Locale.ROOT));
            ticket = o.group(2);
        }
        Map<String, StringBuilder> f = new HashMap<>();
        List<DraftChecker.Citation> rests = new ArrayList<>();
        String field = null;
        for (String line : answer.split("\n")) {
            Matcher m = FIELD.matcher(line);
            if (m.matches()) {
                field = m.group(1).toUpperCase(Locale.ROOT);
                line = m.group(2);
                if (line.isBlank()) continue;
            }
            if (field == null || field.equals("OUTCOME")) continue;
            if (field.equals("RESTS ON")) {
                Matcher it = ITEM.matcher(line);
                if (!it.matches()) continue;
                String text = quoted(it.group(3));
                int at = it.group(2) == null ? 0 : Integer.parseInt(it.group(2));
                rests.add(new DraftChecker.Citation(it.group(1), text, false, at));
                continue;
            }
            f.computeIfAbsent(field, k -> new StringBuilder()).append(line.strip()).append(' ');
        }
        List<String> where = new ArrayList<>();
        for (String w : text(f, "WHERE").replaceAll("\\([^)]*\\)", " ").split("[,;]")) {
            String p = path(w);
            if (p != null) where.add(p);
        }
        return new Parsed(outcome, ticket, blank(text(f, "TITLE")), where, blank(text(f, "CAUSE")), rests,
                blank(text(f, "RELATED")), blank(text(f, "DECISIONS")), blank(text(f, "FIX")),
                blank(text(f, "INSTRUMENT")), blank(text(f, "DOD")), blank(text(f, "REASON")));
    }

    /**
     * A source path as models write it -- with backticks, a method after it ({@code #m}, {@code .m()}), or the way the
     * roadmap names code ({@code analysis/structure/WiringFactsAnalyzer}) -- as a file path: the path-like token,
     * {@code .java} added when it has no extension. Whether the file exists is checked afterwards.
     */
    static String path(String written) {
        for (String tok : written.replace("`", " ").strip().split("\\s+")) {
            String t = tok.replaceAll("[#:].*$", "").replaceAll("\\.[a-z]\\w*\\(.*$", "").replaceAll("[.,;]+$", "");
            if (!(t.contains("/") || t.matches("[A-Z]\\w+(\\.java)?"))) continue;
            return t.matches(".*\\.[a-zA-Z]{1,5}$") ? t : t + ".java";
        }
        return null;
    }

    private static String text(Map<String, StringBuilder> f, String key) {
        StringBuilder b = f.get(key);
        return b == null ? "" : b.toString().strip();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String quoted(String rest) {
        String r = rest.strip();
        int a = r.indexOf('"');
        int b = r.lastIndexOf('"');
        return a >= 0 && b > a ? r.substring(a + 1, b) : r;
    }

    private static final Pattern TICKET_ID = Pattern.compile("\\bT\\d-[A-Z0-9]+(?:-\\d+)?\\b");

    /** What does not hold in the answer, said so the model can correct it; null when everything holds. */
    static String objection(Parsed p, DraftChecker.Sources lookup, Map<String, Ticket> tickets) {
        if (p.outcome == null) return "Your answer has no OUTCOME line. Begin it with OUTCOME: FILE, APPEND <id>, RECURRENCE <id> or PROPOSAL.";
        if (p.outcome == Outcome.PROPOSAL) return null;
        List<String> wrong = new ArrayList<>();
        if (p.outcome == Outcome.APPEND || p.outcome == Outcome.RECURRENCE) {
            Ticket t = p.ticket == null ? null : tickets.get(p.ticket);
            if (t == null) wrong.add("OUTCOME " + p.outcome + " names no ticket the roadmap has.");
            else if (p.outcome == Outcome.APPEND && !t.owns()) wrong.add(p.ticket + " is closed; a fault it covered that came back is a RECURRENCE.");
            else if (p.outcome == Outcome.RECURRENCE && t.owns()) wrong.add(p.ticket + " is " + status(t.marker()) + ", not closed: its fault is still its own -- APPEND to it.");
        }
        for (String[] f : new String[][]{{"TITLE", p.title}, {"CAUSE", p.cause}, {"RELATED", p.related},
                {"DECISIONS", p.decisions}, {"FIX", p.fix}, {"INSTRUMENT", p.instrument}, {"DOD", p.dod}}) {
            if (f[1] == null) wrong.add(f[0] + " is empty.");
        }
        if (p.where.isEmpty()) wrong.add("WHERE names no source path.");
        for (String w : p.where) {
            if (DraftChecker.source(w, lookup) == null) {
                wrong.add("There is no source file " + w + " in Autobuilder's source tree. Use #Probe files <regex> to find its path.");
            }
        }
        if (p.restsOn.isEmpty()) wrong.add("RESTS ON is empty: name at least one line, copied exactly, that the cause rests on.");
        for (DraftChecker.Citation c : p.restsOn) {
            DraftChecker.Lines src = DraftChecker.source(c.source(), lookup);
            if (src == null) wrong.add("There is no source named " + c.source() + ".");
            else if (DraftChecker.checkable(c.text()) && src.find(c.text()) < 0) {
                wrong.add("\"" + cut(c.text(), 160) + "\" is not in " + c.source() + ". Quote only what a probe showed you.");
            }
        }
        if (p.related != null) {
            Matcher m = TICKET_ID.matcher(p.related);
            while (m.find()) if (!tickets.containsKey(m.group())) wrong.add("RELATED names " + m.group() + ", which the roadmap does not have.");
        }
        return wrong.isEmpty() ? null : String.join("\n", wrong);
    }

    private static String status(char marker) {
        return switch (marker) {
            case ' ' -> "open";
            case '~' -> "in progress";
            case 'x' -> "built";
            case '>' -> "deferred";
            case 'n' -> "declined";
            case 'o' -> "obsoleted";
            case 's' -> "subsumed";
            case 'r' -> "retracted";
            default -> String.valueOf(marker);
        };
    }

    private static String cut(String s, int n) {
        String t = s == null ? "" : s.strip();
        return t.length() <= n ? t : t.substring(0, n) + " ...";
    }

    /** The paths of a project's text files, relative to its root, in order -- for an investigation to read which exist. */
    public static List<String> fileList(Path root) {
        if (root == null || !Files.isDirectory(root)) return List.of();
        return new ProjectTree(root).files().stream().map(f -> f.toString().replace('\\', '/')).toList();
    }

    private static List<String> read(Path p) {
        try {
            return p != null && Files.isRegularFile(p) ? Files.readAllLines(p) : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }
}
