package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * T4-MJ: four per-goal counters were renamed on 2026-12-09 -- one claimed a reset it never had, the others used legal
 * words for planning counts. A project stored before keeps its counts under the new names when it is loaded again.
 */
class GoalCounterNamesTest {

    @TempDir
    Path project;

    private GoalPlannerService planner() throws Exception {
        var planner = PlannerJournals.planner(new FileService(project.toString(), new ObjectMapper()),
                mock(GoalGraphService.class), new GoalPlannerConfigProperties());
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).load();
        return planner;
    }

    @Test
    void countsStoredUnderTheEarlierNamesAreReadUnderTheNewOnes() throws Exception {
        var stored = planner();
        Commands.of(stored).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(stored).addSubGoal("parser", "Parse ledger entries", false, "root");
        var metadata = stored.goalEntity("parser").getMetadata();
        metadata.put("consecutiveSuppressedEvictions", 2);
        metadata.put("rehabilitationVotes", 1);
        metadata.put("rehabilitationVoteLastCycle", "cycle-7");
        metadata.put("rehabilitationCount", 1);
        Commands.of(stored).persist();

        var loaded = planner().goalEntity("parser");

        assertThat(loaded.getMetadata())
                .containsEntry(GoalWorkingState.POSTPONED_GIVE_UPS, 2)
                .containsEntry("reproposals", 1)
                .containsEntry("lastReproposedCycle", "cycle-7")
                .containsEntry("reactivations", 1)
                .doesNotContainKeys("consecutiveSuppressedEvictions", "rehabilitationVotes",
                        "rehabilitationVoteLastCycle", "rehabilitationCount");
    }
}
