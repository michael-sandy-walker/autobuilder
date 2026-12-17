package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * T4-MJ: the planner loads its tree from its own record, GoalStack; the journal is applied at the first cycle
 * boundary. The graph is history, read only for a project whose GoalStack is gone.
 */
class GoalTreeLoadTest {

    @TempDir
    Path project;

    private GoalPlannerService planner(GoalGraphService graph) throws Exception {
        var planner = PlannerJournals.planner(new FileService(project.toString(), new ObjectMapper()), graph,
                new GoalPlannerConfigProperties());
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).load();
        return planner;
    }

    @Test
    void aProjectWithAGoalStackLoadsItAndNeverReadsTheGraph() throws Exception {
        var stored = planner(mock(GoalGraphService.class));
        Commands.of(stored).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(stored).addSubGoal("parser", "Parse ledger entries", false, "root");

        var graph = mock(GoalGraphService.class);
        var loaded = planner(graph);

        assertThat(loaded.getGoalById("parser")).isNotNull();
        verify(graph, never()).findAll();
    }

    @Test
    void aGoalStackRecordsItsFormat_anUnversionedOneLoads_aNewerOneIsRefused() throws Exception {
        var stored = planner(mock(GoalGraphService.class));
        Commands.of(stored).resetInitialGoal("root", "Keep a balanced ledger");
        var file = project.resolve("meta/GoalStack.json");
        assertThat(Files.readString(file)).contains("\"formatVersion\" : 1");

        Files.writeString(file, Files.readString(file).replace("\"formatVersion\" : 1,", ""));
        assertThat(planner(mock(GoalGraphService.class)).getRootGoal().getId()).isEqualTo("root");

        Files.writeString(file, Files.readString(file).replace("\"formatVersion\" : 1", "\"formatVersion\" : 2"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> planner(mock(GoalGraphService.class)))
                .isInstanceOf(com.walpro.autobuilder.persistence.StoredFormat.NewerFormatException.class);
    }

    @Test
    void aProjectWhoseGoalStackIsGoneIsReadFromTheGraphAndItsGoalStackWrittenAgain() throws Exception {
        var root = new GoalEntity("root", "Keep a balanced ledger", "system", GoalType.GOAL, null);
        var parser = new GoalEntity("parser", "Parse ledger entries", "planner", GoalType.SUBGOAL, "root");
        root.getSubGoals().add(parser);
        var graph = mock(GoalGraphService.class);
        when(graph.findAll()).thenReturn(List.of(root, parser));

        var loaded = planner(graph);

        assertThat(loaded.getRootGoal().getId()).isEqualTo("root");
        assertThat(loaded.getGoalById("parser")).isNotNull();
        assertThat(Files.readString(project.resolve("meta/GoalStack.json"))).contains("Parse ledger entries");
    }
}
