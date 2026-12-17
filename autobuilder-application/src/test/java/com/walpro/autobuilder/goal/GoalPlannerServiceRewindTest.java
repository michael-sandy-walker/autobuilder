package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalTransition;
/**
 * T4-DQ blocker 1, the payoff: goal status was mutated in place, so a run could not return to
 * what a goal WAS. These are the two halves a rewind has to move — the status, and whether the
 * goal had been thought of at all.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GoalPlannerServiceRewindTest {

    @TempDir
    Path tmp;

    @Mock private GoalGraphService goalGraphService;
    @Mock private GoalPlannerConfigProperties goalPlannerConfig;

    private GoalPlannerService service;
    private GoalTransitionLog log;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tmp.toString(), mapper);
        log = new GoalTransitionLog(fileService, mapper);
        service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        Commands.of(service).setGoalTransitionLog(log);
        service.setCurrentCycleContext(CycleContextData.builder().cycleName("cycle-9").build());
    }

    @Test
    @DisplayName("a completed goal goes back to what it was before it was completed")
    void completedGoalIsRestoredToItsEarlierStatus() {
        installTree(goal("root", null, GoalStatus.ACTIVE), goal("s1", "root", GoalStatus.COMPLETED));
        long cut = log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        cut = log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        log.append("s1", "ACTIVE", "COMPLETED", GoalTransition.Kind.CHANGED, "cycle-2", "done");

        com.walpro.autobuilder.goal.GoalTreeSync.RewindResult result = com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(
                log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

        assertThat(service.getGoalById("s1").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("s1").getCompleted()).isNull();
        assertThat(result.statusesRestored()).isEqualTo(1);
        assertThat(result.currentSubGoalId()).isEqualTo("s1");
    }

    @Test
    @DisplayName("a goal planned after the cut point is rewound out of existence, not left behind")
    void goalsPlannedAfterTheCutAreRewoundOut() {
        installTree(goal("root", null, GoalStatus.ACTIVE),
                goal("s1", "root", GoalStatus.ACTIVE),
                goal("s2", "root", GoalStatus.ACTIVE));
        log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        long cut = log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        log.append("s2", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-2", null);

        com.walpro.autobuilder.goal.GoalTreeSync.RewindResult result = com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(
                log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

        assertThat(service.getGoalById("s2")).isNull();
        assertThat(result.goalsRewoundOut()).isEqualTo(1);
        verify(goalGraphService).markRewoundOut(anyList(), anyString());
    }

    @Test
    @DisplayName("a goal pruned since the cut point is brought back, not silently left out")
    void prunedGoalsAreRestoredFromTheGraph() {
        // The fold knows a goal existed at the cut but not what it said, so the text comes from the
        // graph. Without this the fold can only ever shrink the tree: it removes what was planned
        // after the checkpoint and is powerless over what was deleted after it — which a cross-run
        // rewind hits hardest, having given the planner longer to prune.
        installTree(goal("root", null, GoalStatus.ACTIVE), goal("s1", "root", GoalStatus.ACTIVE));
        log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        long cut = log.append("pruned", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);

        GoalEntity fromGraph = goal("pruned", "root", GoalStatus.ACTIVE);
        org.mockito.Mockito.when(goalGraphService.findById("pruned"))
                .thenReturn(java.util.Optional.of(fromGraph));

        com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

        assertThat(service.getGoalById("pruned"))
                .as("it existed at the cut point, so the restored tree must contain it")
                .isNotNull();
        assertThat(service.getGoalById("pruned").getDescription()).isEqualTo("desc-pruned");
    }

    @Test
    @DisplayName("the rewind's own writes are appended as history, never rewritten over it")
    void theRewindIsItselfRecorded() {
        installTree(goal("root", null, GoalStatus.ACTIVE), goal("s1", "root", GoalStatus.COMPLETED));
        log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        long cut = log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        log.append("s1", "ACTIVE", "COMPLETED", GoalTransition.Kind.CHANGED, "cycle-2", "done");
        int before = log.readAll().size();

        com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

        assertThat(log.readAll()).hasSizeGreaterThan(before);
        assertThat(log.readAll()).anyMatch(t -> t.kind() == GoalTransition.Kind.REWOUND
                && "s1".equals(t.goalId()) && "ACTIVE".equals(t.to()));
        // the earlier lines are untouched — the log only ever grows
        assertThat(log.readAll().subList(0, before))
                .noneMatch(t -> t.kind() == GoalTransition.Kind.REWOUND);
    }

    @Test
    @DisplayName("the pointer falls back to a live leaf when the checkpoint's subgoal is gone")
    void pointerFallsBackWhenTheRestoredSubgoalIsGone() {
        installTree(goal("root", null, GoalStatus.ACTIVE), goal("s1", "root", GoalStatus.ACTIVE));
        long cut = log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        cut = log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);

        com.walpro.autobuilder.goal.GoalTreeSync.RewindResult result = com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(
                log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "gone");

        assertThat(result.currentSubGoalId()).isEqualTo("s1");
    }

    private static GoalEntity goal(String id, String parentId, GoalStatus status) {
        GoalEntity g = new GoalEntity(id, "desc-" + id, "planner",
                parentId == null ? GoalType.GOAL : GoalType.SUBGOAL, parentId);
        g.setStatus(status);
        if (status == GoalStatus.COMPLETED) g.setCompleted(java.time.Instant.now());
        return g;
    }

    /**
     * Across a lineage the root is a different goal, and the fold removes the live one because it
     * did not exist at the cut. Restoring statuses and the leaf while leaving the root behind left
     * the pointer aimed at a goal the map no longer held, and the loop threw
     * {@code Parent goal not found: <live root>} on its first tick after a rewind that had
     * reported one divergence (2026-09-14).
     */
    @Test
    @DisplayName("the root moves to the one the checkpoint recorded")
    void rootGoalIsRestoredFromTheCheckpoint() {
        // The live tree, from the run doing the rewinding.
        installTree(goal("live-root", null, GoalStatus.ACTIVE),
                goal("live-sub", "live-root", GoalStatus.ACTIVE));

        // The cut point's tree, which the fold says existed and the graph can supply.
        GoalEntity foreignRoot = goal("foreign-root", null, GoalStatus.ACTIVE);
        GoalEntity foreignLeaf = goal("foreign-leaf", "foreign-root", GoalStatus.ACTIVE);
        org.mockito.Mockito.when(goalGraphService.findById("foreign-root"))
                .thenReturn(java.util.Optional.of(foreignRoot));
        org.mockito.Mockito.when(goalGraphService.findById("foreign-leaf"))
                .thenReturn(java.util.Optional.of(foreignLeaf));

        com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(
                Map.of("foreign-root", GoalStatus.ACTIVE, "foreign-leaf", GoalStatus.ACTIVE),
                java.util.Set.of("foreign-root", "foreign-leaf"),
                "foreign-leaf",
                "foreign-root");

        assertThat(service.getRootGoal().getId()).isEqualTo("foreign-root");
        assertThat(service.getGoalById("live-root"))
                .as("the live root did not exist at the cut and is rewound out")
                .isNull();
    }

    /** A root the restore cannot actually produce is not adopted — better a stale root than a
     *  pointer into nothing, which is the failure this whole path exists to avoid. */
    @Test
    @DisplayName("a root that is not in the restored map is refused")
    void aRootThatCannotBeResolvedIsNotAdopted() {
        installTree(goal("live-root", null, GoalStatus.ACTIVE),
                goal("live-sub", "live-root", GoalStatus.ACTIVE));

        com.walpro.autobuilder.testsupport.TreeSync.of(service).restoreGoalStateAsOf(Map.of(), java.util.Set.of("live-root", "live-sub"),
                "live-sub", "a-root-nobody-has");

        assertThat(service.getRootGoal().getId()).isEqualTo("live-root");
    }

    private void installTree(GoalEntity root, GoalEntity... subgoals) {
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        for (GoalEntity sg : subgoals) goalMap.put(sg.getId(), sg);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, root.getId());
    }
}
