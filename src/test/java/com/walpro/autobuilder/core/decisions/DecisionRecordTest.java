package com.walpro.autobuilder.core.decisions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-FB: the record is appended to and never rewritten; each entry reads back whole, with a stable id. */
class DecisionRecordTest {

    @Test
    void anEntryIsAppended_neverRewritten_andReadsBackWhole(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        var first = record.append("run-1", DecisionRecord.Kind.DRAFT_CHECKED, "a draft", "kept", "because",
                List.of(new DecisionRecord.Read("digest.txt", 2, "the line", true)),
                new DecisionRecord.Check("KEEP", List.of()), null);
        byte[] before = Files.readAllBytes(record.file());

        var second = record.append("run-1", DecisionRecord.Kind.TICKET_CHANGED, "T9-X", "appended a note", "why",
                List.of(), null, first.id());

        byte[] after = Files.readAllBytes(record.file());
        assertThat(after).startsWith(before);
        assertThat(Files.readAllLines(record.file())).hasSize(2);
        assertThat(record.entries()).containsExactly(first, second);
        assertThat(second.id()).startsWith("dec-").isNotEqualTo(first.id());
        assertThat(second.revises()).isEqualTo(first.id());
        assertThat(record.file()).isEqualTo(project.resolve("meta/decisions.ndjson"));
    }

    @Test
    void aTornLineIsSkipped_andLeftAsItIs(@TempDir Path project) throws Exception {
        DecisionRecord record = new DecisionRecord(project);
        var kept = record.append("r", DecisionRecord.Kind.DRAFT_CHECKED, "on", "d", "w", null, null, null);
        Files.writeString(record.file(), "{\"id\":\"dec-torn", java.nio.file.StandardOpenOption.APPEND);

        assertThat(record.entries()).containsExactly(kept);
        assertThat(Files.readString(record.file())).endsWith("{\"id\":\"dec-torn");
    }
}
