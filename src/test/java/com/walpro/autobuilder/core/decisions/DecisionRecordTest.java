package com.walpro.autobuilder.core.decisions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-FB: the record is appended to and never rewritten; each entry reads back whole, with a stable id. */
class DecisionRecordTest {

    private static final DecisionRecord.Run RUN =
            new DecisionRecord.Run("stuck-alternation", "lineage-1", "2026-11-17T22:50:08Z", "2026-11-17_22-50-08", null);

    /** Entries appended before 2026-11-22 named their run in one string; they still read, the string as the label. */
    @Test
    void anEntryWrittenBeforeTheSharedIds_stillReads(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        Files.createDirectories(record.file().getParent());
        Files.writeString(record.file(), "{\"id\":\"dec-old\",\"at\":\"2026-11-21T21:15:03Z\",\"run\":\"2026-11-17_22-50-08\","
                + "\"kind\":\"DRAFT_CHECKED\",\"on\":\"t\",\"decision\":\"d\",\"why\":\"w\",\"read\":[],\"checker\":null,\"revises\":null}\n");
        record.append(RUN, DecisionRecord.Kind.NOTHING_TO_FILE, "the run", List.of(), "nothing", "w", null, null, null);

        assertThat(record.entries()).hasSize(2);
        assertThat(record.entries().get(0).run().label()).isEqualTo("2026-11-17_22-50-08");
        assertThat(record.entries().get(1).run()).isEqualTo(RUN);
        assertThat(Files.readAllLines(record.file()).get(1))
                .contains("\"run\":{\"project\":\"stuck-alternation\",\"lineage\":\"lineage-1\"", "\"tickets\":[]");
    }

    @Test
    void anEntryIsAppended_neverRewritten_andReadsBackWhole(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        var first = record.append(RUN, DecisionRecord.Kind.DRAFT_CHECKED, "a draft", List.of("T4-EU"), "kept", "because",
                List.of(new DecisionRecord.Read("digest.txt", 2, "the line", true)),
                new DecisionRecord.Check("KEEP", List.of()), null);
        byte[] before = Files.readAllBytes(record.file());

        var second = record.append(RUN, DecisionRecord.Kind.TICKET_CHANGED, "T9-X", List.of("T9-X"), "appended a note", "why",
                List.of(), null, first.id());

        byte[] after = Files.readAllBytes(record.file());
        assertThat(after).startsWith(before);
        assertThat(Files.readAllLines(record.file())).hasSize(2);
        assertThat(record.entries()).containsExactly(first, second);
        // made of ids already shared: the run archive's stamp and the entry's number among that run's
        assertThat(first.id()).isEqualTo("2026-11-17_22-50-08#1");
        assertThat(second.id()).as("a decision on a ticket is numbered by the ticket").isEqualTo("T9-X#1");
        assertThat(second.revises()).isEqualTo(first.id());
        assertThat(record.file()).isEqualTo(project.resolve("meta/decisions.ndjson"));
    }

    @Test
    void anIdFallsBackToTheRunsStart_thenToNow_andReviewsReadUnderEitherKeyName(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        var started = new DecisionRecord.Run("p", null, "2026-11-21T23:30:55.161+01:00", null, null);
        assertThat(record.append(started, DecisionRecord.Kind.NOTHING_TO_FILE, "o", null, "d", "w", null, null, null).id())
                .isEqualTo("2026-11-21_23-30-55#1");
        assertThat(record.append(null, DecisionRecord.Kind.TICKET_CHANGED, "o", null, "d", "w", null, null, null).id())
                .matches("\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d#1");
        Files.writeString(project.resolve(DecisionRecord.REVIEWS),
                "{\"decision\": \"a\", \"v\u0065rdict\": \"AGREE\", \"reason\": \"r\"}\n"
                        + "{\"decision\": \"b\", \"assessment\": \"QUESTION\", \"reason\": \"q\", \"reviewer\": \"op\"}\n");
        assertThat(record.reviews()).extracting(DecisionRecord.Review::assessment).containsExactly("AGREE", "QUESTION");
    }

    @Test
    void aTornLineIsSkipped_andLeftAsItIs(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        var kept = record.append(RUN, DecisionRecord.Kind.DRAFT_CHECKED, "on", null, "d", "w", null, null, null);
        Files.writeString(record.file(), "{\"id\":\"dec-torn", java.nio.file.StandardOpenOption.APPEND);

        assertThat(record.entries()).containsExactly(kept);
        assertThat(Files.readString(record.file())).endsWith("{\"id\":\"dec-torn");
    }
}
