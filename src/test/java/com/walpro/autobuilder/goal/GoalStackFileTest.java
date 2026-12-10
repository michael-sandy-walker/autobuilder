package com.walpro.autobuilder.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
class GoalStackFileTest {
    @TempDir Path project;

    @Test
    void theTreeIsWrittenNestedInCreationOrderAndReadBackWithItsPointer() throws Exception {
        var file = new GoalStackFile(new FileService(project.toString(), new ObjectMapper()));
        var root = new GoalEntity("root", "Keep a balanced ledger", "system", GoalType.GOAL, null);
        var credits = new GoalEntity("credits", "Record credits", "planner", GoalType.SUBGOAL, "root");
        var debits = new GoalEntity("debits", "Record debits", "planner", GoalType.SUBGOAL, "root");
        debits.setCreated(Instant.parse("2026-12-07T10:00:00Z"));
        credits.setCreated(Instant.parse("2026-12-07T10:05:00Z"));

        assertThat(file.read()).isEmpty();
        file.write(List.of(root, credits, debits), "root", "debits");

        var loaded = file.read().orElseThrow();
        assertThat(loaded.currentSubGoalId()).isEqualTo("debits");
        assertThat(loaded.root().getId()).isEqualTo("root");
        assertThat(loaded.root().getSubGoals()).extracting(GoalEntity::getId).containsExactly("debits", "credits");
    }

    @Test
    void aWriteWithoutARootKeepsTheTreeOfTheDocumentUntilItStartsOver() throws Exception {
        var file = new GoalStackFile(new FileService(project.toString(), new ObjectMapper()));
        var root = new GoalEntity("root", "Keep a balanced ledger", "system", GoalType.GOAL, null);
        file.write(List.of(root), "root", null);

        file.write(List.of(), null, null);
        assertThat(Files.readString(project.resolve(GoalStackFile.PATH))).contains("goalTree");

        file.startOver();
        file.write(List.of(), null, null);
        assertThat(Files.readString(project.resolve(GoalStackFile.PATH))).doesNotContain("goalTree");
    }
}
