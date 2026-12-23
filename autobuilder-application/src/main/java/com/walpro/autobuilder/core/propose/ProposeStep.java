package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * T4-FC: the propose step of Autobuilder's own development cycle (T4-EZ), inside Autobuilder. After a run -- at the end
 * of each pause episode, or when asked -- it builds the run's digest ({@link RunDigest}), lets the drafter propose
 * changes to Autobuilder's own code ({@link TicketDrafter}), checks each draft by reading the run
 * ({@link DraftChecker}) and records every draft with the check beside it in the project's decision record
 * ({@link DecisionRecord}); "nothing to file" is recorded too. A Claude session reviews the record later (M-H);
 * nothing waits for that.
 *
 * <p>The checker annotates and does not drop (T4-FA, 2026-11-21). The step never touches the run: it reads files the
 * run left and writes only {@code meta/decisions.ndjson} and {@code meta/propose/}. It runs off the cycle thread, one
 * at a time; a request while one runs is skipped and says so.
 *
 * <p>Owns the proposals under meta/propose/, the decision record (meta/decisions.ndjson). Reads the run's logs and
 * records, Autobuilder's roadmap and sources. Commands a ticket in Autobuilder's roadmap, for a draft the check kept.
 */
@Slf4j
@Service
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "running only keeps two proposals from overlapping; a rewound run has none in flight")
public class ProposeStep {

    public static final String DIR = "meta/propose";

    private final TicketDrafter drafter;
    private final DraftChecker checker;
    private final TicketInvestigator investigator;

    /** T4-FE: Autobuilder's own source tree, which a draft's investigation reads; relative to the working directory. */
    @Value("${autobuilder.propose.source-tree:src/main/java}")
    private String sourceTree = "src/main/java";
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "propose-step");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean();

    @Value("${autobuilder.propose.at-run-end:true}")
    private boolean atRunEnd = true;

    /** Autobuilder's own roadmap, read for its index and as the recorded decisions; relative to the working directory. */
    @Value("${autobuilder.propose.roadmap:.claude-memory/roadmap.md}")
    private String roadmap = ".claude-memory/roadmap.md";

    @Autowired
    public ProposeStep(TicketDrafter drafter, DraftChecker checker, TicketInvestigator investigator) {
        this.investigator = investigator;
        this.drafter = drafter;
        this.checker = checker;
    }

    /** What one proposal did: the drafts recorded, or why there were none. */
    public record Outcome(String run, int drafts, boolean nothingToFile, String note) {
    }

    /**
     * T4-EZ: whether Autobuilder acts on what it checked -- creates and changes its roadmap tickets, and follows the
     * reviews of its earlier decisions. The user, 2026-11-21: it "may close or change our tickets on its own".
     */
    @Value("${autobuilder.propose.act:true}")
    private boolean act = true;

    /** The run archive's stamp, when a harness archives the run (preflight passes it); empty otherwise. */
    @Value("${autobuilder.propose.archive:}")
    private String archive = "";

    /** The project this run context is pointed at. */
    @Value("${file.base-path:}")
    private String basePath = "";

    /** At a pause episode's end: starts the step on this run's project in the background, when switched on. */
    public void atRunEnd() {
        if (atRunEnd && !basePath.isBlank()) start(project());
    }

    public Path project() {
        return Path.of(basePath).toAbsolutePath().normalize();
    }

    /** Starts the step in the background; false when one is already running. */
    public boolean start(Path project) {
        if (!running.compareAndSet(false, true)) {
            log.info("T4-FC: a proposal is already running; this request is skipped");
            return false;
        }
        worker.submit(() -> {
            try {
                propose(project);
            } catch (RuntimeException e) {
                log.warn("T4-FC: the propose step failed -- {}", e.toString());
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    public boolean running() {
        return running.get();
    }

    /** The step itself, on the calling thread. */
    public Outcome propose(Path project) {
        Path roadmapFile = Path.of(roadmap);
        DecisionRecord.Run run = run(project, archive);
        String runText = describe(run);
        DecisionRecord record = new DecisionRecord(project);
        String digest = RunDigest.of(project);
        List<String> index = RoadmapIndex.of(roadmapFile);
        Path dir = project.resolve(DIR);
        write(dir.resolve("digest.txt"), digest);
        log.info("T4-FC: proposing from run {} -- digest {} chars, roadmap index {} tickets", runText, digest.length(), index.size());

        // the run's sources as the run left them: read BEFORE any model call of this step, whose prompts and answers
        // this JVM logs into the same autobuilder.log (field, 2026-11-21: the draft's own words were then "found")
        Map<String, List<String>> runSources = sources(project, dir.resolve("digest.txt"), roadmapFile);
        TicketActions actions = act ? actions(roadmapFile, record, runSources, project.resolve("output")) : null;
        if (actions != null) followReviews(actions, record, project);
        TicketDrafter.Drafting drafting = drafter.draft(index, digest);
        if (drafting.answer() != null) write(dir.resolve("drafter-answer.txt"), drafting.answer());
        if (!drafting.answered()) {
            log.info("T4-FC: no usable answer from the drafter; nothing recorded");
            return new Outcome(runText, 0, false, "the drafter gave no usable answer");
        }
        if (drafting.drafts().isEmpty()) {
            record.append(run, DecisionRecord.Kind.NOTHING_TO_FILE, "the run " + runText, List.of(),
                    "nothing to file for Autobuilder's own code from this run",
                    drafting.nothingToFile() ? "the drafter found nothing Autobuilder should change"
                            : "the drafter returned no draft", List.of(), null, null);
            return new Outcome(runText, 0, true, null);
        }
        DraftChecker.Sources sources = new DraftChecker.Sources(runSources,
                Files.isDirectory(project.resolve("output")) ? project.resolve("output") : null, "roadmap.md",
                yardstickResult(project));
        int n = 0;
        for (TicketDrafter.Draft d : drafting.drafts().subList(0, Math.min(5, drafting.drafts().size()))) {
            DraftChecker.Checked c = checker.checkAndRecord(d.title(), tickets(d, index), checked(d), whole(d), sources,
                    null, record, run);
            log.info("T4-FC: draft '{}' -- checker {}", d.title(), c == null ? null : c.result().outcome());
            if (actions != null && c != null) {
                try {
                    actions.act(c.entry(), project.getFileName().toString());
                } catch (RuntimeException e) {
                    log.warn("T4-EZ: acting on draft '{}' failed -- {}", d.title(), e.toString());
                }
            }
            n++;
        }
        return new Outcome(runText, n, false, null);
    }

    /** T4-FJ: the head of an operator's finding in the record; the finding as a draft (JSON) follows it. */
    public static final String OPERATOR = "the operator's finding:\n";

    /**
     * T4-FJ: a finding the operator handed Autobuilder (from the Observatory), investigated and acted on as a kept draft
     * is -- recorded first as the operator's, then filed, appended or left a proposal by the same investigation.
     *
     * @param project the project whose run is the evidence, or null for none (then Autobuilder's code, roadmap and
     *                memory index are the sources)
     * @param text    the operator's words; the first line is the title
     * @param about   the decision or ticket it concerns, by id, or null
     * @return the entry of what was made of it (a ticket created or appended to), empty when it stays a proposal
     */
    public Optional<DecisionRecord.Entry> fromOperator(Path project, String text, String about) {
        Path roadmapFile = Path.of(roadmap);
        DecisionRecord record = project != null ? new DecisionRecord(project) : DecisionRecord.besideRoadmap(roadmapFile);
        DecisionRecord.Run run = project != null ? run(project, archive)
                : new DecisionRecord.Run("autobuilder", null, java.time.OffsetDateTime.now().toString(), null, null);
        String body = text == null ? "" : text.strip();
        String title = body.lines().findFirst().orElse("the operator's finding");
        if (title.length() > 140) title = title.substring(0, 140) + " ...";
        List<String> tickets = new java.util.ArrayList<>();
        String concerns = "";
        if (about != null && !about.isBlank()) {
            if (about.matches("T\\d-[A-Z0-9-]+")) {
                tickets.add(about);
            } else {
                List<DecisionRecord> where = project != null
                        ? List.of(record, DecisionRecord.besideRoadmap(roadmapFile)) : List.of(record);
                for (DecisionRecord rec : where) {
                    for (DecisionRecord.Entry e : rec.entries()) {
                        if (!about.equals(e.id())) continue;
                        tickets.addAll(e.tickets());
                        String d = e.decision() == null ? "" : e.decision();
                        concerns = "\n\nThe decision it concerns (" + e.id() + ", " + e.kind() + "): " + e.on() + "\n"
                                + (d.length() > 3000 ? d.substring(0, 3000) + " ..." : d)
                                + (e.why() == null ? "" : "\nWhy it was decided so: " + e.why());
                    }
                }
            }
        }
        java.util.Map<String, Object> draft = new java.util.LinkedHashMap<>();
        draft.put("title", title);
        draft.put("observed", body + concerns);
        draft.put("suspected_cause", "");
        draft.put("tier", "");
        draft.put("existing_ticket", tickets.isEmpty() ? null : tickets.get(0));
        draft.put("definition_of_done", "");
        String json;
        try {
            json = new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(draft);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        DecisionRecord.Entry finding = record.append(run, DecisionRecord.Kind.OPERATOR_FINDING, title, tickets,
                OPERATOR + json, "the operator's finding, written in the Observatory", List.of(),
                new DecisionRecord.Check("OPERATOR", List.of()), null, about == null || about.isBlank() ? null : about);
        log.info("T4-FJ: the operator's finding '{}' recorded as {}", title, finding.id());
        Map<String, List<String>> runSources = project == null ? Map.of()
                : sources(project, project.resolve(DIR).resolve("digest.txt"), roadmapFile);
        TicketActions actions = actions(roadmapFile, project != null ? record : null, runSources,
                project == null ? null : project.resolve("output"));
        return actions.act(finding, project == null ? null : project.getFileName().toString());
    }

    /** Only the review follow-up, without a new proposal: for a review appended after the run's step ran. */
    public int followReviews(Path project) {
        Path roadmapFile = Path.of(roadmap);
        DecisionRecord record = project == null ? null : new DecisionRecord(project);
        Map<String, List<String>> sources = project == null ? Map.of()
                : sources(project, project.resolve(DIR).resolve("digest.txt"), roadmapFile);
        TicketActions actions = actions(roadmapFile, record, sources, project == null ? null : project.resolve("output"));
        return actions.followReviews(record,
                project == null ? null : project.getFileName().toString()).size();
    }

    /**
     * The actions on Autobuilder's roadmap, each draft investigated first (T4-FE) against the run's sources as given,
     * Autobuilder's source tree, the roadmap and the memory index beside it.
     */
    TicketActions actions(Path roadmapFile, DecisionRecord record, Map<String, List<String>> runSources) {
        return actions(roadmapFile, record, runSources, null);
    }

    /**
     * @param projectTree the run's project files (its final tree); their paths are given to the investigation as
     *                    {@code project-files.txt}, so what it says of the target's files (which types sit beside which)
     *                    rests on this run's tree, not on an older ticket's (T4-FE replay, 2026-11-22)
     */
    TicketActions actions(Path roadmapFile, DecisionRecord record, Map<String, List<String>> runSources, Path projectTree) {
        Map<String, List<String>> run = new LinkedHashMap<>(runSources);
        run.remove("roadmap.md");
        List<String> files = TicketInvestigator.fileList(projectTree);
        if (!files.isEmpty()) run.put("project-files.txt", files);
        TicketInvestigator.Sources in = new TicketInvestigator.Sources(run, Path.of(sourceTree), roadmapFile,
                roadmapFile.resolveSibling("MEMORY.md"));
        return new TicketActions(new RoadmapWriter(roadmapFile), DecisionRecord.besideRoadmap(roadmapFile), record,
                entry -> investigator == null ? null : investigator.investigate(investigatedText(entry), in));
    }

    /** The draft as its investigation reads it: every field the drafter wrote, and what the checker said. */
    public static String investigatedText(DecisionRecord.Entry e) {
        String text = e.decision() == null ? "" : e.decision().replace(DraftChecker.KEPT, "");
        return text + "\n\nThe checker (" + (e.checker() == null ? "none" : e.checker().outcome()) + "): " + e.why();
    }

    /** Follows the reviews not yet followed (Autobuilder's own record, this project's); never stops the step. */
    static void followReviews(TicketActions actions, DecisionRecord record, Path project) {
        try {
            var done = actions.followReviews(record, project.getFileName().toString());
            if (!done.isEmpty()) log.info("T4-EZ: followed {} review(s)", done.size());
        } catch (RuntimeException e) {
            log.warn("T4-EZ: following the reviews failed -- {}", e.toString());
        }
    }

    /** The draft as the record keeps it: every field the drafter wrote. */
    static String whole(TicketDrafter.Draft d) {
        if (d.json() == null) return checked(d);
        try {
            return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(d.json());
        } catch (IOException e) {
            return d.json().toString();
        }
    }

    /** The draft as the checker was measured on it: title, what was observed, the suspected cause. */
    static String checked(TicketDrafter.Draft d) {
        ObjectMapper m = new ObjectMapper();
        ObjectNode o = m.createObjectNode();
        o.put("title", d.title());
        o.put("observed", d.observed());
        o.put("suspected_cause", d.suspectedCause());
        if (d.existingTicket() != null && !d.existingTicket().isBlank() && !"null".equals(d.existingTicket())) {
            o.put("existing_ticket", d.existingTicket());
        }
        try {
            return m.writerWithDefaultPrettyPrinter().writeValueAsString(o);
        } catch (IOException e) {
            return o.toString();
        }
    }

    private static Map<String, List<String>> sources(Path project, Path digest, Path roadmap) {
        Map<String, List<String>> s = new LinkedHashMap<>();
        put(s, "behaviour.ndjson", project.resolve("logs/behaviour.ndjson"));
        put(s, "autobuilder.log", project.resolve("logs/autobuilder.log"));
        put(s, "digest.txt", digest);
        put(s, "roadmap.md", roadmap);
        return s;
    }

    private static void put(Map<String, List<String>> s, String name, Path p) {
        try {
            if (Files.isRegularFile(p)) s.put(name, Files.readAllLines(p, StandardCharsets.UTF_8));
        } catch (IOException e) {
            // a log in another encoding: read what decodes
            try {
                s.put(name, new String(Files.readAllBytes(p), StandardCharsets.UTF_8).lines().toList());
            } catch (IOException ignored) {
                // unreadable: the checker goes without it
            }
        }
    }

    private static String yardstickResult(Path project) {
        Path v = project.resolve(RunDigest.YARDSTICK_RESULT);
        try {
            return Files.isRegularFile(v) ? Files.readString(v, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** A ticket the drafter named, when the roadmap has it -- an id it made up is not a shared id. */
    static List<String> tickets(TicketDrafter.Draft d, List<String> index) {
        String id = d.existingTicket() == null ? "" : d.existingTicket().strip();
        if (id.isEmpty()) return List.of();
        for (String line : index) {
            if (line.startsWith(id + " ")) return List.of(id);
        }
        return List.of();
    }

    static String describe(DecisionRecord.Run run) {
        return run.project() + " started " + run.started() + (run.archive() == null ? "" : " (archive " + run.archive() + ")");
    }

    /** The run by the ids already shared: the project, its lineage, when the run started, the archive's stamp. */
    static DecisionRecord.Run run(Path project, String archive) {
        String lineage = RunDigest.read(project.resolve("meta/run-identity.json")).path("lineageId").asText("unrecorded");
        List<com.fasterxml.jackson.databind.JsonNode> evs = new ArrayList<>();
        for (var e : RunDigest.events(project.resolve("logs/behaviour.ndjson"))) {
            if ("run_started".equals(e.path("event").asText())) {
                evs.add(e);
                break;
            }
        }
        String started = evs.isEmpty() ? null : evs.get(0).path("timestamp").asText(null);
        return new DecisionRecord.Run(project.getFileName().toString(), lineage.equals("unrecorded") ? null : lineage,
                started, archive == null || archive.isBlank() ? null : archive, null);
    }

    private static void write(Path p, String text) {
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.info("T4-FC: could not write {} -- {}", p, e.getMessage());
        }
    }
}
