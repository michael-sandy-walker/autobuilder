package com.walpro.autobuilder.core.decisions;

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
import java.util.UUID;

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

    public enum Kind { DRAFT_CHECKED, NOTHING_TO_FILE, TICKET_CREATED, TICKET_CHANGED, TICKET_CLOSED, MEMORY_WRITTEN }

    /** A line a decision rests on, and whether its source holds it. */
    public record Read(String source, int line, String text, boolean holds) {
    }

    /** What the checker said of the decision before it was taken; null fields when there was no check. */
    public record Check(String outcome, List<String> objections) {
    }

    public record Entry(String id, Instant at, String run, Kind kind, String on, String decision, String why,
                        List<Read> read, Check checker, String revises) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;

    public DecisionRecord(Path projectDir) {
        this.file = projectDir.resolve(FILE);
    }

    public Path file() {
        return file;
    }

    /** Appends one entry with a fresh id and the time now; returns it. */
    public synchronized Entry append(String run, Kind kind, String on, String decision, String why, List<Read> read,
                                     Check checker, String revises) {
        Entry e = new Entry("dec-" + UUID.randomUUID(), Instant.now(), run, kind, on, decision, why,
                read == null ? List.of() : List.copyOf(read), checker, revises);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, MAPPER.writeValueAsString(e) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            throw new UncheckedIOException("T4-FB: decision not recorded in " + file, ex);
        }
        return e;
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
