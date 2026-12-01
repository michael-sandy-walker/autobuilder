package com.walpro.autobuilder.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.config.GoalPlannerConfigProperties;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;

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
        service = new GoalPlannerService(fileService, goalGraphService, goalPlannerConfig);
        service.setGoalTransitionLog(log);
        service.setCurrentCycleContext(CycleContextData.builder().cycleName("cycle-9").build());
    }

    @Test
    @DisplayName("a completed goal goes back to what it was before it was completed")
    void completedGoalIsRestoredToItsEarlierStatus() {
        installTree(goal("root", null, GoalStatus.ACTIVE), goal("s1", "root", GoalStatus.COMPLETED));
        long cut = log.append("root", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        cut = log.append("s1", null, "ACTIVE", GoalTransition.Kind.CREATED, "cycle-1", null);
        log.append("s1", "ACTIVE", "COMPLETED", GoalTransition.Kind.CHANGED, "cycle-2", "done");

        GoalPlannerService.RewindResult result = service.restoreGoalStateAsOf(
                log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

        assertThat(service.getGoalById("s1").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("s1").getCompleted()).isNull();
        assertThat(result.statusesRestored()).isEqualTo(1);
        assertThat(result.currentSubGoalId()).isEqualTo("s1");
    }

    @Test
    void legacyFoldKeepsTheTwoStepRetirementAndTheRecordedCriteriaBank() throws Exception {
        GoalEntity retired = goal("leaf", "root", GoalStatus.SUBSUMED);
        retired.getMetadata().put("criteriaPassStatus", Map.of("1", true));
        installTree(goal("root", null, GoalStatus.ACTIVE), retired);
        Path transitions = tmp.resolve(GoalTransitionLog.LOG_PATH);
        Files.createDirectories(transitions.getParent());
        Files.writeString(transitions, """
                {"seq":1,"goalId":"root","to":"ACTIVE","kind":"CREATED","at":"2026-07-06T15:00:00Z"}
                {"seq":2,"goalId":"leaf","to":"ACTIVE","kind":"CREATED","at":"2026-07-06T15:00:01Z"}
                {"seq":3,"cycleId":"cycle-5","goalId":"leaf","from":"ACTIVE","to":"GIVEN_UP","kind":"CHANGED","at":"2026-07-06T15:00:02Z"}
                {"seq":4,"cycleId":"cycle-5","goalId":"leaf","from":"GIVEN_UP","to":"SUBSUMED","kind":"CHANGED","at":"2026-07-06T15:00:03Z"}
                """);

        assertThat(log.statusesAsOf(3)).containsEntry("leaf", GoalStatus.GIVEN_UP);
        assertThat(log.statusesAsOf(4)).containsEntry("leaf", GoalStatus.SUBSUMED);
        var rewind = service.restoreGoalStateAsOf(log.statusesAsOf(2), log.goalsExistingAsOf(2), "leaf", "root");

        assertThat(rewind.currentSubGoalId()).isEqualTo("leaf");
        assertThat(service.getGoalById("leaf").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getCriteriaPassStatus(service.getGoalById("leaf"))).containsExactlyEntriesOf(Map.of(1, true));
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

        GoalPlannerService.RewindResult result = service.restoreGoalStateAsOf(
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

        service.restoreGoalStateAsOf(log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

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

        service.restoreGoalStateAsOf(log.statusesAsOf(cut), log.goalsExistingAsOf(cut), "s1");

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

        GoalPlannerService.RewindResult result = service.restoreGoalStateAsOf(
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

        service.restoreGoalStateAsOf(
                Map.of("foreign-root", GoalStatus.ACTIVE, "foreign-leaf", GoalStatus.ACTIVE),
                java.util.Set.of("foreign-root", "foreign-leaf"),
                "foreign-leaf",
                "foreign-root");

        assertThat(ReflectionTestUtils.getField(service, "rootGoalId")).isEqualTo("foreign-root");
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

        service.restoreGoalStateAsOf(Map.of(), java.util.Set.of("live-root", "live-sub"),
                "live-sub", "a-root-nobody-has");

        assertThat(ReflectionTestUtils.getField(service, "rootGoalId")).isEqualTo("live-root");
    }

    private void installTree(GoalEntity root, GoalEntity... subgoals) {
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        for (GoalEntity sg : subgoals) goalMap.put(sg.getId(), sg);
        ReflectionTestUtils.setField(service, "goalMap", goalMap);
        ReflectionTestUtils.setField(service, "rootGoalId", root.getId());
    }
}
