package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.testsupport.PlannerJournals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * T4-MD step 3: reading the current subgoal never moves the pointer or decides the root. Before, the getter did both
 * when nothing was current, so any reader could close the root (landIntent did, 2026-12-07). The cycle settles the
 * pointer where it means to.
 */
class ReadingTheCurrentSubgoalTest {

    private GoalPlannerService planner;
    private GoalProgression progression;

    @BeforeEach
    void setUp() {
        planner = PlannerJournals.spiedPlanner(mock(FileService.class), mock(GoalGraphService.class),
                mock(GoalPlannerConfigProperties.class));
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("entries", "Record ledger entries", true);
        progression = spy(new GoalProgression(planner));
    }

    @Test
    void withNothingLeftAReadLeavesTheRootAloneAndSettlingDecidesIt() {
        GoalEntities.goal(planner, "entries").setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.testsupport.PlannerPointer.point(planner, null);

        assertThat(planner.getCurrentSubGoal()).isNull();
        assertThat(planner.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);
        verify(progression, never()).autoCompleteRootIfSatisfied();

        progression.settleCurrentSubGoal();

        verify(progression).autoCompleteRootIfSatisfied();
    }

    @Test
    void withWorkLeftAReadLeavesThePointerAndSettlingMakesTheWorkCurrent() {
        com.walpro.autobuilder.testsupport.PlannerPointer.point(planner, null);

        assertThat(planner.getCurrentSubGoal()).isNull();
        assertThat(planner.peekCurrentSubGoal()).isNull();

        assertThat(progression.settleCurrentSubGoal().getId()).isEqualTo("entries");
        assertThat(planner.getCurrentSubGoal().getId()).isEqualTo("entries");
    }
}
