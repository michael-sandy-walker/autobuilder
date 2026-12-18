package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.model.GoalProgressState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
/**
 * T4-CD slice 1: {@link ResumeRegrounding}, the resume re-grounding move. Banked reads on ACTIVE
 * subgoals are dropped (loaded state is hypothesis; the loop re-derives them against the
 * restored artifact); terminal goals keep their banks (the completion edge re-verifies the
 * whole ledger before any closure).
 */
class ResumeRegroundingTest {

    private GoalFixture service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        FileService fileService = mock(FileService.class);
        GoalGraphService goalGraphService = mock(GoalGraphService.class);
        GoalPlannerConfigProperties config = mock(GoalPlannerConfigProperties.class);

        when(config.isMigrateToGraph()).thenReturn(false);
        doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        Path goalFile = tempDir.resolve("GoalStack.json");
        when(fileService.resolveSecurePath("meta/GoalStack.json")).thenReturn(goalFile);
        when(fileService.existsResolved(goalFile)).thenReturn(false);

        service = PlannerJournals.planner(fileService, goalGraphService, config);
        com.walpro.autobuilder.testsupport.TreeSync.of(service).load();
    }

    @Test
    void aResumedPlannerChoosesTheSameGoalsInTheSameOrderAfterACompletedSibling() throws IOException {
        var files = new FileService(tempDir.resolve("project").toString(), new com.fasterxml.jackson.databind.ObjectMapper());
        var live = PlannerJournals.planner(files, mock(GoalGraphService.class), new GoalPlannerConfigProperties());
        com.walpro.autobuilder.testsupport.TreeSync.of(live).load();
        Commands.of(live).resetInitialGoal("root", "Keep a balanced ledger");
        for (var id : List.of("debits", "credits", "balance")) {
            Commands.of(live).addSubGoal(id, "Implement the " + id + " part of the ledger", id.equals("debits"), "root");
        }
        Progression.of(live).applyGoalProgress("debits", GoalProgressState.FULFILLED, "debits recorded");
        assertThat(live.getCurrentSubGoalId()).isEqualTo("credits");

        var resumed = PlannerJournals.planner(files, mock(GoalGraphService.class), new GoalPlannerConfigProperties());
        com.walpro.autobuilder.testsupport.TreeSync.of(resumed).load();
        assertThat(resumed.getCurrentSubGoalId()).isEqualTo("credits");
        for (var planner : List.of(live, resumed)) {
            Progression.of(planner).applyGoalProgress("credits", GoalProgressState.FULFILLED, "credits recorded");
        }
        assertThat(resumed.getCurrentSubGoalId()).isEqualTo(live.getCurrentSubGoalId()).isEqualTo("balance");
    }

    @Test
    void reground_clearsActiveBanks_keepsTerminalBanks() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-active", "Implement the Book resource", true, "root");
        Commands.of(service).addSubGoal("sub-done", "Implement the Member resource", false, "root");
        Commands.of(service).setAcceptanceCriteria("sub-active", List.of("books endpoint answers 200"));
        Commands.of(service).setAcceptanceCriteria("sub-done", List.of("members endpoint answers 200"));
        Commands.of(service).saveCriteriaPassStatus("sub-active", Map.of(1, true));
        Commands.of(service).saveCriteriaPassStatus("sub-done", Map.of(1, true));
        Progression.of(service).transitionGoal("sub-done", GoalStatus.COMPLETED, "verified");

        int touched = new ResumeRegrounding(com.walpro.autobuilder.testsupport.Tree.of(service), com.walpro.autobuilder.testsupport.Commands.of(service)).reground("resume re-ground");

        assertThat(touched).isEqualTo(1);
        assertThat(service.getCriteriaPassStatus(service.getGoalById("sub-active"))).isEmpty();
        assertThat(service.getCriteriaPassStatus(service.getGoalById("sub-done")))
                .containsEntry(1, true);
    }

    @Test
    void reground_dropsPersistedRunScopedRequestsAndStreaks() {
        // The first-field-resume defect (2026-07-17 run 3): the parent run's persisted
        // subgoal-scoped requests restored into cycle 1 and suppressed the cycle-start window
        // seeding — evolution starved 21 cycles to an honest stall. Across a run boundary the
        // entity-persisted brake state is the parent's and must reset.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        service.saveSubgoalRequests("sub-1", List.of(new com.walpro.autobuilder.run.ChannelRequest(
                com.walpro.autobuilder.run.SignalType.of("REPETITION_DETECTED"),
                3.0, "test", "sub-1", 2, null, Map.of())));
        service.saveCriteriaFailStreak("sub-1", Map.of(1, 4));

        int touched = new ResumeRegrounding(com.walpro.autobuilder.testsupport.Tree.of(service), com.walpro.autobuilder.testsupport.Commands.of(service)).reground("resume re-ground");

        assertThat(touched).isEqualTo(1);
        assertThat(service.getSubgoalRequests(service.getGoalById("sub-1"))).isEmpty();
        assertThat(service.getCriteriaFailStreak(service.getGoalById("sub-1"))).isEmpty();
    }

    @Test
    void reground_nothingToDrop_isaNoOp() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("endpoint answers 200"));

        assertThat(new ResumeRegrounding(com.walpro.autobuilder.testsupport.Tree.of(service), com.walpro.autobuilder.testsupport.Commands.of(service)).reground("resume re-ground")).isZero();
    }
}
