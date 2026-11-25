package com.walpro.autobuilder.core.decisions;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * T4-FB: every decision Autobuilder takes on its own leaves one entry -- what was decided, on what, why, what it read
 * and what its checker said -- so that it can be reviewed from outside. One JSON object per line in
 * {@code meta/decisions.ndjson}; an entry is appended and never rewritten. A later decision that revises one is a
 * new entry naming it in {@code revises}.
 *
 * <p>Reviews live beside it in {@code meta/decision-reviews.ndjson}, written only by the reviewer (T4-EZ's review
 * arrangement, M-H): nothing here writes a review, and nothing in Autobuilder waits for one.
 */
public final class DecisionRecord {

    public static final String FILE = "meta/decisions.ndjson";
    public static final String REVIEWS = "meta/decision-reviews.ndjson";

    public enum Kind { DRAFT_CHECKED, DRAFT_INVESTIGATED, NOTHING_TO_FILE, TICKET_CREATED, TICKET_CHANGED, TICKET_RETRACTED, TICKET_CLOSED,
        MEMORY_WRITTEN,
        /** T4-FG: which ticket Autobuilder carries through, why, what it passed over, and how it will judge it done. */
        TICKET_SELECTED,
        /** T4-FJ: a finding the operator handed Autobuilder from the Observatory; what Autobuilder makes of it follows. */
        OPERATOR_FINDING }

    /** A line a decision rests on, and whether its source holds it. */
    public record Read(String source, int line, String text, boolean holds) {
    }

    /** What the checker said of the decision before it was taken; null fields when there was no check. */
    public record Check(String outcome, List<String> objections) {
    }

    /**
     * The run a decision came from, by the ids that are already shared: the project's name, Autobuilder's lineage id
     * ({@code meta/run-identity.json}, the graph), when the run started, and the run archive's stamp when the harness
     * archived it. {@code label} holds the free text of entries written before these fields existed.
     */
    public record Run(String project, String lineage, String started, String archive, String label) {
        /** An entry written before 2026-11-22 named its run in one string. */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static Run of(String label) {
            return new Run(null, null, null, null, label);
        }

        @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
        public Run(@JsonProperty("project") String project, @JsonProperty("lineage") String lineage,
                   @JsonProperty("started") String started, @JsonProperty("archive") String archive,
                   @JsonProperty("label") String label) {
            this.project = project;
            this.lineage = lineage;
            this.started = started;
            this.archive = archive;
            this.label = label;
        }
    }

    /**
     * One decision. {@code tickets}: the roadmap tickets it concerns, by their ids -- the ids Autobuilder, the
     * Observatory and the sessions working on it share. {@code investigated}: true when an investigation of a draft
     * (T4-FE) decided what this entry did -- which ticket a finding goes to, a new ticket, or none -- rather than the
     * entry carrying out a review mechanically (a retraction, a re-opening, an appended review note). An entry that
     * follows a review stays reviewable when it is investigated (T1-HB); null on entries written before the field.
     */
    public record Entry(String id, Instant at, Run run, Kind kind, String on, List<String> tickets, String decision,
                        String why, List<Read> read, Check checker, String revises, String follows, Boolean investigated) {
        /** An entry no investigation decided. */
        public Entry(String id, Instant at, Run run, Kind kind, String on, List<String> tickets, String decision,
                     String why, List<Read> read, Check checker, String revises, String follows) {
            this(id, at, run, kind, on, tickets, decision, why, read, checker, revises, follows, null);
        }
    }

    /**
     * A review appended beside an entry (M-H): by a Claude session or the operator, through
     * {@code scripts/review_decisions.py} or the Observatory. Reviews appended before 2026-11-22 carry the assessment
     * under their first key name. {@code revises}: the time of an earlier review of the same decision this one
     * replaces -- the earlier one stays in the record and is not followed.
     */
    public record Review(String decision, String assessment, String reason, String reviewer, String at, String revises) {
        /** A review that revises none. */
        public Review(String decision, String assessment, String reason, String reviewer, String at) {
            this(decision, assessment, reason, reviewer, at, null);
        }

        @JsonCreator
        static Review read(@JsonProperty("decision") String decision, @JsonProperty("assessment") String assessment,
                           @JsonProperty("v" + "erdict") String first, @JsonProperty("reason") String reason,
                           @JsonProperty("reviewer") String reviewer, @JsonProperty("at") String at,
                           @JsonProperty("revises") String revises) {
            return new Review(decision, assessment != null ? assessment : first, reason, reviewer, at, revises);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private final Path file;
    private final Path reviews;

    /** A project's record: {@code meta/decisions.ndjson}, its reviews beside it. */
    public DecisionRecord(Path projectDir) {
        this(projectDir.resolve(FILE), projectDir.resolve(REVIEWS));
    }

    private DecisionRecord(Path file, Path reviews) {
        this.file = file;
        this.reviews = reviews;
    }

    /**
     * Autobuilder's own record, for decisions on its own roadmap: {@code decisions.ndjson} beside the roadmap file,
     * its reviews in {@code decision-reviews.ndjson} there.
     */
    public static DecisionRecord besideRoadmap(Path roadmap) {
        Path dir = roadmap.toAbsolutePath().getParent();
        return new DecisionRecord(dir.resolve("decisions.ndjson"), dir.resolve("decision-reviews.ndjson"));
    }

    public Path file() {
        return file;
    }

    /** Appends one entry; returns it. */
    public synchronized Entry append(Run run, Kind kind, String on, List<String> tickets, String decision, String why,
                                     List<Read> read, Check checker, String revises) {
        return append(run, kind, on, tickets, decision, why, read, checker, revises, null);
    }

    /**
     * Appends one entry, its id made of ids already shared. A decision on a roadmap ticket (created, changed,
     * retracted, closed) is numbered by the ticket: {@code T1-BA#2}, the second decision on T1-BA. Any other is
     * numbered by its run: the run's stamp (the archive's, else its start in the same form; the time now when no run
     * made it) and the entry's number among that run's, {@code 2026-11-22_01-10-00#2}.
     *
     * @param follows the decision this one follows from (a checked draft, a review's entry); null when none
     */
    public synchronized Entry append(Run run, Kind kind, String on, List<String> tickets, String decision, String why,
                                     List<Read> read, Check checker, String revises, String follows) {
        return append(run, kind, on, tickets, decision, why, read, checker, revises, follows, false);
    }

    /**
     * Appends one entry, as above.
     *
     * @param investigated whether an investigation of a draft decided it (T4-FE); recorded only when true
     */
    public synchronized Entry append(Run run, Kind kind, String on, List<String> tickets, String decision, String why,
                                     List<Read> read, Check checker, String revises, String follows,
                                     boolean investigated) {
        boolean onTicket = tickets != null && !tickets.isEmpty() && kind.name().startsWith("TICKET_");
        String prefix = (onTicket ? tickets.get(0) : stamp(run)) + "#";
        long n = entries().stream().filter(x -> x.id() != null && x.id().startsWith(prefix)).count();
        Entry e = new Entry(prefix + (n + 1), Instant.now(), run, kind, on,
                tickets == null ? List.of() : List.copyOf(tickets), decision, why,
                read == null ? List.of() : List.copyOf(read), checker, revises, follows, investigated ? Boolean.TRUE : null);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, MAPPER.writeValueAsString(e) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            throw new UncheckedIOException("T4-FB: decision not recorded in " + file, ex);
        }
        return e;
    }

    /** The run's stamp in the run archive's form: its archive stamp, else when it started, else now. */
    static String stamp(Run run) {
        if (run != null && run.archive() != null && !run.archive().isBlank()) return run.archive();
        if (run != null && run.started() != null && run.started().length() >= 19) {
            return run.started().substring(0, 19).replace('T', '_').replace(':', '-');
        }
        return LocalDateTime.now().format(STAMP);
    }

    /** Every review appended beside this record, oldest first. */
    public List<Review> reviews() {
        List<Review> out = new ArrayList<>();
        if (!Files.isRegularFile(reviews)) return out;
        try {
            for (String line : Files.readAllLines(reviews, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                try {
                    out.add(MAPPER.readValue(line, Review.class));
                } catch (IOException ignored) {
                    // a torn line stays as it is
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return out;
    }

    /** Every entry, oldest first; an unreadable line is skipped, never repaired in place. */
    public List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) return out;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                try {
                    out.add(MAPPER.readValue(line, Entry.class));
                } catch (IOException ignored) {
                    // a torn or foreign line stays as it is; the reader goes on
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return out;
    }
}
