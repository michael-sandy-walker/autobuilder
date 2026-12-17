package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
class GoalPlannerServiceTerminalParentGuardTest {

    private GoalPlannerService service;
    private FileService fileService;
    private GoalGraphService goalGraphService;
    private GoalPlannerConfigProperties config;

    @BeforeEach
    void setUp() {
        fileService = Mockito.mock(FileService.class);
        goalGraphService = Mockito.mock(GoalGraphService.class);
        config = Mockito.mock(GoalPlannerConfigProperties.class);
        service = PlannerJournals.planner(fileService, goalGraphService, config);
    }

    @Test
    void addSubGoal_reopensCompletedParent() {
        Commands.of(service).addInitialGoal("root", "Root goal");
        Commands.of(service).addSubGoal("child1", "First child", false, "root");
        Progression.of(service).transitionGoal("child1", GoalStatus.COMPLETED, "done");
        Progression.of(service).transitionGoal("root", GoalStatus.COMPLETED, "done");

        Commands.of(service).addSubGoal("child2", "Second child", false, "root");

        GoalEntity root = service.goalEntity("root");
        assertEquals(GoalStatus.ACTIVE, root.getStatus(),
                "T4-FK: parent must be re-opened to ACTIVE when a subgoal is injected under it");
        GoalEntity child2 = service.goalEntity("child2");
        assertNotNull(child2, "subgoal must exist after injection under COMPLETED parent");
        assertEquals(GoalStatus.ACTIVE, child2.getStatus(),
                "new subgoal must be ACTIVE");
        assertEquals(0, service.assertGoalTreeIntegrity(),
                "T1-DD: no COMPLETED-parent/ACTIVE-children violations after re-open");
        assertNull(root.getCompleted(), "a re-opened goal is no longer marked completed");
        Mockito.verify(goalGraphService, Mockito.atLeastOnce()).save(Mockito.argThat(
                g -> "root".equals(g.getId()) && g.getStatus() == GoalStatus.ACTIVE));
    }

    @Test
    void addSubGoal_givenUpParentStillWorks() {
        Commands.of(service).addInitialGoal("root", "Root goal");
        Commands.of(service).addSubGoal("child1", "First child", false, "root");
        Progression.of(service).transitionGoal("child1", GoalStatus.GIVEN_UP, "stuck");

        Commands.of(service).addSubGoal("child2", "Replacement", false, "child1");

        GoalEntity child2 = service.goalEntity("child2");
        assertNotNull(child2);
        assertEquals(GoalStatus.ACTIVE, child2.getStatus());
    }
}
