package com.walpro.autobuilder.core.carry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.client.dto.ChatResponse;
import com.walpro.autobuilder.client.dto.Message;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-FG rule 1 and 3: Autobuilder chooses the ticket it carries through, from its roadmap as it stood at the pinned
 * commit, and states before any code exists why, what it passed over, which files the change touches and what will show
 * it done.
 *
 * <p>The choice is the model's: the rule ticket is quoted to it whole, with every open ticket's id, status and title;
 * it names the tickets it wants to read, then chooses on their full text. Only what can be checked structurally is
 * checked here -- the chosen ticket is open at the commit and is not the rule itself, the tickets passed over exist,
 * the files exist at the commit, a check is named. Whether the choice follows the rule's prose (its pool, its
 * eligibility) is the model's to apply and the reviewer's to judge; code reading prose to enforce it would be a second
 * author of the rule.
 */
@Slf4j
@Component
public class TicketSelector {

    static final String SHORTLIST = """
            You are the development lead of Autobuilder, a system that evolves software projects with language models.
            You will carry ONE ticket of Autobuilder's own roadmap all the way through: choose it, change Autobuilder's code
            on a copy taken at commit {commit}, check the change, and record the outcome against the ticket's id. How to do
            that is written in ticket {rule}, quoted in full below; follow it.

            Below the rule is every OPEN ticket of the roadmap at that commit: its id, its status and its title.
            First step: name the tickets you want to read in full before you choose (at most {max}).

            Answer with JSON only: {"read": ["<ticket id>", ...]}

            === THE RULE: TICKET {rule} ===
            {ruleText}

            === OPEN TICKETS ===
            {index}
            """;

    static final String CHOOSE = """
            You are the development lead of Autobuilder, a system that evolves software projects with language models.
            You will carry ONE ticket of Autobuilder's own roadmap all the way through: choose it, change Autobuilder's code
            on a copy taken at commit {commit}, check the change, and record the outcome against the ticket's id. How to do
            that is written in ticket {rule}, quoted in full below; follow it.

            Choose the ticket now. Ground every reason in the tickets' own text, and write it for a reader who has not read
            the tickets: say what a thing does, not the short labels a ticket uses for it internally (write "the check that
            reports a missing evaluation", not "A1"). Then, before any code exists, say:
            - which tickets you passed over, each with its reason;
            - the files of Autobuilder's code your change will touch, as repository paths at that commit (the copy you
              work on is cut around them; name existing files only -- new files come later);
            - what will show the ticket done: the instrument (a test, a replay, or a field run), what it checks, and on
              which tree it is run;
            - the files or folders of the repository OUTSIDE src/ that the check reads (recorded run trees under data/,
              for example), as repository paths, under "data". The copy holds source files only; these are copied into
              its test resources at the same path, so a test can read them there. Name the smallest paths that hold
              what the check reads -- a run's whole folder carries its logs and checkpoints. An empty list when the
              check reads nothing outside src/.
            {objections}
            Answer with JSON only:
            {"ticket": "<id>", "reason": "...",
             "passed_over": [{"ticket": "<id>", "reason": "..."}],
             "files": ["src/main/java/..."],
             "acceptance_check": {"instrument": "test | replay | field run", "what": "...", "tree": "...",
                                  "data": ["data/..."]}}

            === THE RULE: TICKET {rule} ===
            {ruleText}

            === OPEN TICKETS ===
            {index}

            === THE TICKETS YOU ASKED TO READ ===
            {bodies}

            === AUTOBUILDER'S SOURCE FILES THESE TICKETS NAME, AS PATHS AT THAT COMMIT ===
            {paths}
            """;

    static final int MAX_READ = 4;
    /** A body's head (the problem, the DoD) and tail (the latest state) when it is longer than a prompt can carry. */
    static final int HEAD = 5000;
    static final int TAIL = 7000;

    /** The model's choice as checked. {@code objections} empty = it holds structurally. */
    public record Selection(String ticket, String reason, List<Passed> passedOver, List<String> files,
                            String instrument, String what, String tree, List<String> data, List<String> read,
                            List<String> objections, String answer) {
        public boolean valid() {
            return ticket != null && objections.isEmpty();
        }
    }

    public record Passed(String ticket, String reason) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern OBJECT = Pattern.compile("\\{.*\\}", Pattern.DOTALL);

    private final LLMClient llm;

    @Autowired
    public TicketSelector(LLMClient llm) {
        this.llm = llm;
    }

    /** Chooses on the roadmap the pinned commit holds; one more attempt when the first answer does not hold. */
    public Selection select(PinnedRevision pinned, String roadmapPath, String rule) {
        String roadmap = pinned.show(roadmapPath);
        String ruleText = RoadmapWriter.ticketText(roadmap, rule)
                .orElseThrow(() -> new IllegalStateException("the roadmap at " + pinned.shortCommit() + " has no " + rule));
        List<RoadmapWriter.Ticket> open = RoadmapWriter.tickets(roadmap).stream()
                .filter(RoadmapWriter.Ticket::live).filter(t -> !t.id().equals(rule)).toList();
        String index = index(open);

        String shortlistAnswer = ask("ticket-selector", fill(SHORTLIST, pinned, rule, ruleText, index, "", ""));
        List<String> read = readList(shortlistAnswer, open);
        String bodies = bodies(roadmap, read);
        String paths = String.join("\n", namedSources(pinned, bodies));

        String objections = "";
        Selection s = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String answer = ask("ticket-selector", fill(CHOOSE, pinned, rule, ruleText, index, bodies, objections)
                    .replace("{paths}", paths.isEmpty() ? "(none of the tickets names a source file of that commit)" : paths));
            s = check(parse(answer, read), pinned, roadmap, rule);
            if (s.valid()) return s;
            log.info("T4-FG: the selection does not hold -- {}", s.objections());
            objections = "\nYour previous answer did not hold: " + String.join("; ", s.objections())
                    + ". Answer again, correcting it.\n";
        }
        return s;
    }

    static String index(List<RoadmapWriter.Ticket> open) {
        StringBuilder b = new StringBuilder();
        for (RoadmapWriter.Ticket t : open) {
            String title = t.header().replaceFirst("^- \\[.\\] \\*\\*" + Pattern.quote(t.id()) + ":?\\s*", "");
            int end = title.indexOf("**");
            if (end > 0) title = title.substring(0, end);
            if (title.length() > 160) title = title.substring(0, 160) + "...";
            b.append(t.id()).append(" [").append(t.marker() == '~' ? "in progress" : "open").append("] ")
                    .append(title.strip()).append('\n');
        }
        return b.toString().stripTrailing();
    }

    static List<String> readList(String answer, List<RoadmapWriter.Ticket> open) {
        Set<String> ids = new LinkedHashSet<>();
        JsonNode root = json(answer);
        if (root != null) {
            for (JsonNode n : root.path("read")) {
                if (n.isTextual() && open.stream().anyMatch(t -> t.id().equals(n.asText().strip()))) ids.add(n.asText().strip());
            }
        }
        return ids.stream().limit(MAX_READ).toList();
    }

    static String bodies(String roadmap, List<String> ids) {
        StringBuilder b = new StringBuilder();
        for (String id : ids) {
            String text = RoadmapWriter.ticketText(roadmap, id).orElse("");
            if (text.length() > HEAD + TAIL) {
                text = text.substring(0, HEAD) + "\n  [... " + (text.length() - HEAD - TAIL)
                        + " characters of later entries left out ...]\n" + text.substring(text.length() - TAIL);
            }
            b.append(text).append("\n\n");
        }
        return b.toString().stripTrailing();
    }

    /** At most this many paths are listed; the tickets' own words name far fewer in practice. */
    static final int MAX_PATHS = 80;
    private static final Pattern TYPE_NAME = Pattern.compile("\\b[A-Z][A-Za-z0-9]+\\b");

    /**
     * The Java sources of the commit whose type name the tickets' text mentions. The tree is the authority on where a
     * class lives; a ticket names it relative to the root package (field, 2026-11-23: the model wrote
     * {@code com/autobuilder/...} for every file of its choice, twice).
     */
    static List<String> namedSources(PinnedRevision pinned, String text) {
        Set<String> names = new java.util.HashSet<>();
        Matcher m = TYPE_NAME.matcher(text);
        while (m.find()) names.add(m.group());
        return pinned.paths().stream()
                .filter(p -> (p.startsWith("src/main/java/") || p.startsWith("src/test/java/")) && p.endsWith(".java"))
                .filter(p -> names.contains(p.substring(p.lastIndexOf('/') + 1, p.length() - 5)))
                .sorted().limit(MAX_PATHS).toList();
    }

    /** The commit's files with this one's file name, for an objection that says where the named class actually is. */
    static List<String> sameName(PinnedRevision pinned, String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return pinned.paths().stream().filter(p -> p.endsWith("/" + name)).sorted().limit(3).toList();
    }

    static Selection parse(String answer, List<String> read) {
        JsonNode root = json(answer);
        if (root == null) {
            return new Selection(null, null, List.of(), List.of(), null, null, null, List.of(), read,
                    List.of("the answer is not the JSON asked for"), answer);
        }
        List<Passed> passed = new ArrayList<>();
        for (JsonNode p : root.path("passed_over")) {
            if (p.isObject()) passed.add(new Passed(text(p, "ticket"), text(p, "reason")));
        }
        List<String> files = new ArrayList<>();
        for (JsonNode f : root.path("files")) if (f.isTextual() && !f.asText().isBlank()) files.add(f.asText().strip());
        JsonNode c = root.path("acceptance_check");
        List<String> data = new ArrayList<>();
        for (JsonNode d : c.path("data")) {
            if (d.isTextual() && !d.asText().isBlank()) data.add(d.asText().strip().replaceAll("/+$", ""));
        }
        return new Selection(text(root, "ticket"), text(root, "reason"), passed, files, text(c, "instrument"),
                text(c, "what"), text(c, "tree"), data, read, List.of(), answer);
    }

    /** The structural checks; the objections are worded for the model, which gets them back on a retry. */
    static Selection check(Selection s, PinnedRevision pinned, String roadmap, String rule) {
        if (!s.objections().isEmpty()) return s;
        List<String> obj = new ArrayList<>();
        List<RoadmapWriter.Ticket> all = RoadmapWriter.tickets(roadmap);
        Optional<RoadmapWriter.Ticket> chosen = all.stream().filter(t -> t.id().equals(s.ticket())).findFirst();
        if (s.ticket() == null || s.ticket().isBlank()) obj.add("no ticket was chosen");
        else if (chosen.isEmpty()) obj.add(s.ticket() + " is not a ticket of the roadmap at that commit");
        else if (!chosen.get().live()) obj.add(s.ticket() + " is not open at that commit");
        else if (s.ticket().equals(rule)) obj.add("the rule ticket itself cannot be the one carried through");
        if (s.reason() == null || s.reason().isBlank()) obj.add("no reason was given for the choice");
        for (Passed p : s.passedOver()) {
            if (p.ticket() == null || all.stream().noneMatch(t -> t.id().equals(p.ticket()))) {
                obj.add("a ticket passed over, " + p.ticket() + ", is not on the roadmap");
            } else if (p.reason() == null || p.reason().isBlank()) {
                obj.add("no reason was given for passing over " + p.ticket());
            }
        }
        if (s.files().isEmpty()) obj.add("no file of Autobuilder's code was named");
        for (String f : s.files()) {
            if (!(f.startsWith("src/main/java/") || f.startsWith("src/test/java/"))) {
                obj.add(f + " is not under src/main/java or src/test/java");
            } else if (!pinned.has(f)) {
                List<String> there = sameName(pinned, f);
                obj.add(f + " does not exist at that commit"
                        + (there.isEmpty() ? "" : " (it has " + String.join(", ", there) + ")"));
            }
        }
        if (s.what() == null || s.what().isBlank()) obj.add("no check was named that will show the ticket done");
        // T4-FI: what the check reads outside src/ is copied from disk at cut time (recorded run trees are untracked, so
        // the commit does not hold them); a path that is not there now could not be copied, and the cut would refuse.
        Path root = pinned.repo().toAbsolutePath().normalize();
        for (String d : s.data()) {
            Path p = root.resolve(d).normalize();
            if (d.startsWith("/") || !p.startsWith(root) || p.equals(root)) {
                obj.add("data path " + d + " is not a path inside the repository");
            } else if (d.startsWith("src/")) {
                obj.add("data path " + d + " is under src/, which the copy holds already: name it under files instead");
            } else if (!Files.exists(p)) {
                obj.add("data path " + d + " does not exist in the repository");
            }
        }
        return new Selection(s.ticket(), s.reason(), s.passedOver(), s.files(), s.instrument(), s.what(), s.tree(),
                s.data(), s.read(), obj, s.answer());
    }

    private String ask(String role, String prompt) {
        try (var scope = LlmCallContext.scope(role, null)) {
            ResponseEntity<ChatResponse> r = llm.ask(List.of(new Message("user", prompt)));
            return r == null || r.getBody() == null ? null : r.getBody().getFirstContent();
        } catch (RuntimeException e) {
            log.info("T4-FG: the selector did not answer -- {}", e.getMessage());
            return null;
        }
    }

    static String fill(String template, PinnedRevision pinned, String rule, String ruleText, String index,
                       String bodies, String objections) {
        return template.replace("{commit}", pinned.shortCommit()).replace("{rule}", rule)
                .replace("{max}", String.valueOf(MAX_READ)).replace("{objections}", objections)
                .replace("{ruleText}", ruleText).replace("{index}", index).replace("{bodies}", bodies);
    }

    private static JsonNode json(String answer) {
        if (answer == null) return null;
        Matcher m = OBJECT.matcher(answer);
        try {
            JsonNode n = m.find() ? MAPPER.readTree(m.group()) : null;
            return n != null && n.isObject() ? n : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode d, String field) {
        JsonNode v = d == null ? null : d.get(field);
        return v == null || v.isNull() ? null : v.isTextual() ? v.asText() : v.toString();
    }
}
