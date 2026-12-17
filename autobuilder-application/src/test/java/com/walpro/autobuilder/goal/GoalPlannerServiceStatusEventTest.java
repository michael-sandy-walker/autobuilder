package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
/**
 * T5-I: the goal_status_changed shadow-diff at the persist() chokepoint and the
 * subgoal_promoted emit on the standard promotion path. Creation and startup load must
 * seed the shadow silently — only real transitions reach the stream.
 */
class GoalPlannerServiceStatusEventTest {

    private GoalPlannerService service;
    private BehaviourLogger behaviourLogger;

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

        behaviourLogger = mock(BehaviourLogger.class);
        service = PlannerJournals.planner(fileService, goalGraphService, config);
        Commands.of(service).setBehaviourLogger(behaviourLogger);
        service.setCurrentCycleContext(CycleContextData.builder().cycleName("cycle-t5i").build());
        com.walpro.autobuilder.testsupport.TreeSync.of(service).load();
    }

    @Test
    void goalCreation_seedsShadowSilently_noStatusEvent() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");

        verify(behaviourLogger, never()).goalStatusChanged(
                anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void transitionToCompleted_emitsActiveToCompleted_once() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("endpoint answers 200"));

        Progression.of(service).transitionGoal("sub-1", GoalStatus.COMPLETED, "verified against code");

        verify(behaviourLogger, times(1)).goalStatusChanged(
                eq("cycle-t5i"), eq("sub-1"), eq("ACTIVE"), eq("COMPLETED"), any());
        // No phantom second transition on subsequent persists.
        Commands.of(service).addSubGoal("sub-2", "Implement the Member resource", false, "root");
        verify(behaviourLogger, times(1)).goalStatusChanged(
                anyString(), eq("sub-1"), anyString(), anyString(), any());
    }

    @Test
    void giveUp_emitsOneDurableTransition() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        // T4-MN: a give-up is the journal's ABANDONED, banked criteria or not -- no second transition follows it
        // (the T2-DR promotion to SUBSUMED ran only without a journal and is gone).
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("done"));
        Commands.of(service).saveCriteriaPassStatus("sub-1", java.util.Map.of(1, true));

        Progression.of(service).transitionGoal("sub-1", GoalStatus.GIVEN_UP, "retry budget exhausted");

        verify(behaviourLogger, times(1)).goalStatusChanged(
                eq("cycle-t5i"), eq("sub-1"), eq("ACTIVE"), eq("GIVEN_UP"), any());
        verify(behaviourLogger, never()).goalStatusChanged(
                anyString(), eq("sub-1"), eq("GIVEN_UP"), eq("SUBSUMED"), any());
    }

    @Test
    void promoteCurrentSubGoal_emitsSubgoalPromoted_withFromAndTo() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        Commands.of(service).addSubGoal("sub-2", "Implement the Member resource", false, "root");
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("endpoint answers 200"));

        Progression.of(service).promoteCurrentSubGoal();

        verify(behaviourLogger, times(1)).subgoalPromoted(eq("cycle-t5i"), eq("sub-1"), eq("sub-2"));
    }

    @Test
    void promoteLastLeaf_emitsSubgoalPromoted_withNullTo() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        // Bank the criterion — an unbanked criterion gets the completed leaf reopened at the
        // closure edge (T1-FG) and re-picked as current, which is its own trace, not this one.
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("endpoint answers 200"));
        Commands.of(service).saveCriteriaPassStatus("sub-1", java.util.Map.of(1, true));

        Progression.of(service).promoteCurrentSubGoal();

        verify(behaviourLogger, times(1)).subgoalPromoted(eq("cycle-t5i"), eq("sub-1"), isNull());
    }

    @Test
    void aReopen_isVisibleInTheStatusStream() {
        // A completed leaf reopened: before T5-I this was reconstructible only from log prose; now both flips are events.
        // (T4-MN: was the T1-FG closure-edge shape, a leaf completed with unbanked criteria; the journal banks every
        // criterion when it closes a goal, and closing the last leaf closes the root, so the reopen is asked directly.)
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("sub-1", "Implement the Book resource", true, "root");
        Commands.of(service).addSubGoal("sub-2", "Implement the Member resource", false, "root");
        Commands.of(service).setAcceptanceCriteria("sub-1", List.of("endpoint answers 200"));

        Progression.of(service).promoteCurrentSubGoal();
        Commands.of(service).reactivateGoal("sub-1");

        verify(behaviourLogger, times(1)).goalStatusChanged(
                eq("cycle-t5i"), eq("sub-1"), eq("ACTIVE"), eq("COMPLETED"), any());
        verify(behaviourLogger, times(1)).goalStatusChanged(
                eq("cycle-t5i"), eq("sub-1"), eq("COMPLETED"), eq("ACTIVE"), any());
    }
}
