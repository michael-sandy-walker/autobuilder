package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.testsupport.AutobuilderServiceBuilder;
import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.RewindPolicy;
import com.walpro.autobuilder.core.checkpoint.RewindService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.CycleResultState;
import com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker;
import com.walpro.autobuilder.testsupport.Run;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4-DQ: the WIRING, which nothing covered until the field run made the gap obvious.
 *
 * <p>{@code RewindPolicy} and {@code RootConvergenceTracker.grinding()} each had their own tests
 * and both passed while the cycle tail consulted a condition 88% of runs never reach. Two correct
 * components joined by a wrong condition is exactly the shape unit tests miss, so the seam gets
 * its own.
 */
class AutobuilderServiceRewindWiringTest {

    private AutobuilderService service;
    private RootConvergenceTracker tracker;
    private RewindPolicy policy;
    private RewindService rewinds;

    @BeforeEach
    void setUp() {
        tracker = mock(RootConvergenceTracker.class);
        policy = mock(RewindPolicy.class);
        rewinds = mock(RewindService.class);
        service = builder().build();
    }

    /** The collaborators every test here uses; a test adds or replaces one and builds its own service. */
    private AutobuilderServiceBuilder builder() {
        return AutobuilderServiceBuilder.service()
                .with(RootConvergenceTracker.class, tracker)
                .with(RewindPolicy.class, policy)
                .with(RewindService.class, rewinds);
    }

    // ---- the operator's rewind: the field defect this test class was widened for ----
    //
    // Four operator rewinds on 2026-09-03 each restored cleanly and were each undone within ten
    // milliseconds. The checkpoint's holders put systemPaused back to false; the cycle context —
    // not a holder — still said GOAL_FULFILLED; the next tick re-ran the fulfilled terminal. No
    // cycle ever ran from the restored state, and the run stayed at one checkpoint.

    @Test
    @DisplayName("an operator rewind settles the stale result, so the next tick runs a cycle rather than re-pausing")
    void anOperatorRewindDoesNotLeaveTheFulfilledResultBehind() {
        when(rewinds.rewindTo(eq("cycle-12"), any(), eq("operator"), anyString()))
                .thenReturn(performed("cycle-12"));
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", null).withCycleResultState(CycleResultState.GOAL_FULFILLED));
        ReflectionTestUtils.setField(Run.of(service), "systemPaused", true);

        var result = Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        assertThat(result).isPresent();
        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleResultState())
                .as("the result of the cycle that was backed out of must not be re-processed")
                .isEqualTo(CycleResultState.CONTINUE);
        assertThat(after.pausedReason()).isNull();
        assertThat(after.goalExhaustedReason()).isNull();
        assertThat(Run.of(service).isPaused()).isFalse();
        assertThat(Run.of(service).userPaused()).isFalse();
        verify(tracker).resyncAfterRewind();
        // the trace names the cycle the loop was AT, not the target twice
        verify(rewinds).rewindTo("cycle-12", CacheMode.FAITHFUL, "operator", "cycle-30");
    }

    @Test
    @DisplayName("a pause the person asked for survives their rewind — rewinding is not resuming")
    void anOperatorRewindKeepsAUserPause() {
        when(rewinds.rewindTo(anyString(), any(), anyString(), anyString()))
                .thenReturn(performed("cycle-12"));
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", "user-pause").withCycleResultState(CycleResultState.CONTINUE));
        ReflectionTestUtils.setField(Run.of(service), "systemPaused", true);

        Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        assertThat(Run.of(service).getContext().orElseThrow().pausedReason()).isEqualTo("user-pause");
        assertThat(Run.of(service).isPaused()).isTrue();
        assertThat(Run.of(service).userPaused()).isTrue();
    }

    @Test
    @DisplayName("a refused operator rewind changes nothing about the carried context")
    void aRefusedOperatorRewindLeavesTheContextAlone() {
        when(rewinds.rewindTo(anyString(), any(), anyString(), anyString()))
                .thenReturn(new RewindService.Result(false, "cycle-12", "no checkpoint for that cycle",
                        null, 0, 0, 0, 0, 0, false, List.of(), null, "none"));
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", null).withCycleResultState(CycleResultState.GOAL_FULFILLED));

        var result = Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        assertThat(result).isPresent();
        assertThat(result.get().performed()).isFalse();
        assertThat(Run.of(service).getContext().orElseThrow().cycleResultState()).isEqualTo(CycleResultState.GOAL_FULFILLED);
        verify(tracker, never()).resyncAfterRewind();
    }

    @Test
    @DisplayName("the policy's rewind settles the result state too — the same stale-context gap, one home")
    void thePolicysRewindSettlesTheResultStateToo() {
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed()));

        rewindBeforeHalting(
                cycle("cycle-30", "root-exhaustion").withCycleResultState(CycleResultState.GOAL_EXHAUSTED));

        assertThat(Run.of(service).getContext().orElseThrow().cycleResultState())
                .as("left as GOAL_EXHAUSTED, the next tick raises the exhaustion halt again")
                .isEqualTo(CycleResultState.CONTINUE);
    }

    @Test
    @DisplayName("a grinding run is rewound mid-run, with no halt anywhere in sight")
    void aGrindingRunIsRewoundWithoutWaitingForTheHalt() {
        when(tracker.grinding()).thenReturn(true);
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed()));

        assertThat(rewindIfGrinding(cycle("cycle-30", null)))
                .as("this is the case the field run exposed: no pausedReason, no brake halt, and "
                        + "the run still needs to back out")
                .isTrue();
        verify(tracker).resyncAfterRewind();
    }

    @Test
    @DisplayName("EVERY honest halt gets the question asked, not just the convergence brake's")
    void everyHonestHaltConsultsTheRewind() {
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed()));

        // The four the ledger actually shows runs dying on, plus the brake's own. A forced run
        // died at cycle 4 on exhaustion-runaway with nobody asking — that is what widened this.
        // T1-GP: all eight halts that judge the path -- the allow-list, in full.
        for (String reason : List.of(RootConvergenceTracker.HALT_SOURCE, "exhaustion-runaway",
                "empty-backlog-injection-limit", "root-exhaustion", "planner-output-truncated",
                "stagnation-runaway", "build-blocked-deadlock", "null-subgoal-halt")) {
            assertThat(rewindBeforeHalting(cycle("cycle-30", reason)))
                    .as("halt reason %s", reason)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("an operator pause, a question to the operator and a breaker suspension are never overridden")
    void someHaltsAreNotOursToOverride() {
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed()));

        assertThat(rewindBeforeHalting(cycle("cycle-30", "user-pause")))
                .as("a person asked the loop to stop; backing up to keep working overrides them")
                .isFalse();
        assertThat(rewindBeforeHalting(cycle("cycle-30", com.walpro.autobuilder.core.engine.StopPolicy.UNANSWERABLE_HALT)))
                .as("T6-U: the frozen tests refuse any path the same way once its work is done")
                .isFalse();
        assertThat(rewindBeforeHalting(cycle("cycle-30", "llm-circuit-breaker")))
                .as("a suspension waiting on the endpoint says nothing about the path being bad")
                .isFalse();
        // T1-GP: the loop asked a person (data/gradient, 2026-11-13: three of four such pauses were rewound), and a
        // pause set from the signal editor -- neither was on the old deny-list.
        assertThat(rewindBeforeHalting(cycle("cycle-30",
                com.walpro.autobuilder.core.stuck.StuckLayer.PAUSE_REASON)))
                .as("a diagnosis request waiting for the operator is not a bad path")
                .isFalse();
        assertThat(rewindBeforeHalting(cycle("cycle-30", "user-edit")))
                .as("a pause set by a person from the signal editor")
                .isFalse();
        assertThat(rewindBeforeHalting(cycle("cycle-30", "some-reason-added-later")))
                .as("a reason nobody listed is left alone: a missed rewind can still be asked for, a wrong one overrides")
                .isFalse();
        verify(policy, never()).considerRewindInsteadOfHalting(anyString(), anyInt());
    }

    @Test
    @DisplayName("a cycle with no halt reason at all is not treated as a halt")
    void noPauseReasonIsNotAHalt() {
        assertThat(rewindBeforeHalting(cycle("cycle-30", null))).isFalse();
        verify(policy, never()).considerRewindInsteadOfHalting(anyString(), anyInt());
    }

    @Test
    @DisplayName("a healthy run is never rewound, and the policy is not even consulted")
    void aHealthyRunIsLeftAlone() {
        when(tracker.grinding()).thenReturn(false);

        assertThat(rewindIfGrinding(cycle("cycle-30", null))).isFalse();
        verify(policy, never()).considerRewindInsteadOfHalting(anyString(), anyInt());
    }

    @Test
    @DisplayName("a rewind clears the halt this cycle raised, so the run continues")
    void aRewindClearsTheHaltAndTheRunContinues() {
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed()));

        rewindBeforeHalting(cycle("cycle-30", "exhaustion-runaway"));

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.pausedReason()).isNull();
        assertThat(after.goalExhaustedReason()).isNull();
    }

    @Test
    @DisplayName("a refused rewind lets the cycle finish normally rather than swallowing it")
    void arefusedRewindDoesNotEndTheCycle() {
        when(tracker.grinding()).thenReturn(true);
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt())).thenReturn(Optional.empty());

        assertThat(rewindIfGrinding(cycle("cycle-30", null)))
                .as("nothing to return to — the run carries on and halts as it always did")
                .isFalse();
        verify(tracker, never()).resyncAfterRewind();
    }

    // ---- T4-EG: Continue is the project as it was left ----

    private com.walpro.autobuilder.core.checkpoint.CheckpointService standingAt(String cycleId) {
        var checkpoints = mock(com.walpro.autobuilder.core.checkpoint.CheckpointService.class);
        var record = mock(com.walpro.autobuilder.run.checkpoint.CheckpointRecord.class);
        when(record.cycleId()).thenReturn(cycleId);
        when(checkpoints.standing()).thenReturn(java.util.Optional.of(record));
        service = builder().with(com.walpro.autobuilder.core.checkpoint.CheckpointService.class, checkpoints).build();
        return checkpoints;
    }

    @Test
    @DisplayName("T4-EG: Continue after a person's stop runs on from the state it was stopped in")
    void continueLiftsAPersonsStop() {
        standingAt("cycle-30");
        CycleContextData stopped = cycle("cycle-29", "user-pause").withCycleResultState(CycleResultState.CONTINUE);
        when(rewinds.rewindTo(eq("cycle-30"), eq(CacheMode.FAITHFUL), eq("continue"), eq("cycle-30")))
                .thenReturn(performed("cycle-30", stopped));
        ReflectionTestUtils.setField(Run.of(service), "systemPaused", true); // as the point's holders restored it

        Run.continueProject(service);

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleName()).as("the carried context as it was, not a fresh one").isEqualTo("cycle-29");
        assertThat(after.pausedReason()).isNull();
        assertThat(Run.of(service).isPaused()).isFalse();
    }

    @Test
    @DisplayName("T4-EG: Continue on a fulfilled project opens it as it was -- fulfilled, halted, nothing re-run")
    void continueKeepsAHaltTheLoopReachedItself() {
        standingAt("cycle-30");
        CycleContextData fulfilled = cycle("cycle-29", null).withCycleResultState(CycleResultState.GOAL_FULFILLED);
        when(rewinds.rewindTo(anyString(), any(), anyString(), anyString())).thenReturn(performed("cycle-30", fulfilled));
        ReflectionTestUtils.setField(Run.of(service), "systemPaused", true);

        Run.continueProject(service);

        assertThat(Run.of(service).getContext().orElseThrow().cycleResultState()).isEqualTo(CycleResultState.GOAL_FULFILLED);
        assertThat(Run.of(service).isPaused()).isTrue();
    }

    @Test
    @DisplayName("T4-EG: with no point to return to, Continue leaves the project as it is on disk")
    void continueWithoutAPointChangesNothing() {
        var checkpoints = mock(com.walpro.autobuilder.core.checkpoint.CheckpointService.class);
        when(checkpoints.standing()).thenReturn(java.util.Optional.empty());
        service = builder().with(com.walpro.autobuilder.core.checkpoint.CheckpointService.class, checkpoints).build();

        Run.continueProject(service);

        verify(rewinds, never()).rewindTo(anyString(), any(), anyString(), anyString());
        assertThat(Run.of(service).getContext()).isEmpty();
    }

    @Test
    @DisplayName("T4-EG: Continue restores the service's own decisions from the point -- the manifest cannot during the service's creation")
    void continueRestoresTheServicesOwnDecisions() {
        var checkpoints = standingAt("cycle-30");
        var point = checkpoints.standing().orElseThrow();
        when(point.holders()).thenReturn(java.util.Map.of("runBrakes", java.util.Map.of(
                "cyclesSincePreserve", 2, "consecutiveZeroWorkCycles", 3, "subgoalRetryCount", java.util.Map.of(),
                "lastEvaluatedScore", "NaN", // as the point writes it
                "systemPaused", true, "pauseEventEmitted", true, "endReportWrittenThisEpisode", true)));
        CycleContextData fulfilled = cycle("cycle-29", null).withCycleResultState(CycleResultState.GOAL_FULFILLED);
        when(rewinds.rewindTo(anyString(), any(), anyString(), anyString())).thenReturn(new RewindService.Result(true,
                "cycle-30", null, CacheMode.FAITHFUL, 12, 0, 0, 0, 0, true,
                List.of("autobuilderService: unresolvable -- currently in creation",
                        "state diverged after restore: holder:runBrakes"), fulfilled, "checkpoint"));

        Run.continueProject(service);

        assertThat(Run.of(service).isPaused()).as("halted, as it was -- the fulfilled terminal is not run again").isTrue();
        assertThat((Boolean) ReflectionTestUtils.getField(Run.of(service), "endReportWrittenThisEpisode")).isTrue();
        assertThat(((com.walpro.autobuilder.core.engine.StopPolicy) ReflectionTestUtils.getField(service, "stopPolicy"))
                .counters().consecutiveZeroWorkCycles()).isEqualTo(3);
        assertThat(Double.isNaN((Double) ReflectionTestUtils.getField(Run.cycleOf(service), "lastEvaluatedScore"))).isTrue();
    }

    @Test
    @DisplayName("T4-EG: while an import waits to be kept or cancelled the loop holds -- not even the last result is processed")
    void theLoopHoldsWhileAnImportIsPending() {
        var planner = mock(com.walpro.autobuilder.goal.GoalFixture.class);
        var purpose = mock(com.walpro.autobuilder.goal.purpose.PurposeService.class);
        when(purpose.pendingImports()).thenReturn(List.of(new com.walpro.autobuilder.run.goal.InputEvent("e", "import",
                "input-2", "reader", null, null, null, null, List.of(), "open", null, "operator", java.time.Instant.now())));
        service = builder().with(com.walpro.autobuilder.goal.GoalFixture.class, planner)
                .with(com.walpro.autobuilder.goal.purpose.PurposeService.class, purpose).build();
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", null).withCycleResultState(CycleResultState.GOAL_FULFILLED));

        ReflectionTestUtils.invokeMethod(Run.of(service), "runCycle", false);

        assertThat(Run.of(service).isPaused()).as("held, not halted: the fulfilled result waits until the import is settled").isFalse();
        assertThat(Run.of(service).getContext().orElseThrow().cycleResultState()).isEqualTo(CycleResultState.GOAL_FULFILLED);
    }

    /** The policy's rewind before a halt, as the cycle takes it: what it settled is written into the run's state. */
    private boolean rewindBeforeHalting(CycleContextData current) {
        var settled = Run.recoveryOf(service).rewindBeforeHalting(current);
        settled.ifPresent(Run.of(service)::settle);
        return settled.isPresent();
    }

    /** The policy's rewind when the run grinds, as the cycle takes it. */
    private boolean rewindIfGrinding(CycleContextData current) {
        var settled = Run.recoveryOf(service).rewindIfGrinding(current);
        settled.ifPresent(Run.of(service)::settle);
        return settled.isPresent();
    }

    private static CycleContextData cycle(String cycleId, String pausedReason) {
        return CycleContextData.builder()
                .cycleName(cycleId)
                .pausedReason(pausedReason)
                .build();
    }

    @Test
    @DisplayName("an adopted project with no goal waits, and a goal releases it")
    void anAdoptedProjectWaitsForAGoal() {
        // The first adopted run died at boot on "Parent goal not found: create-basic-structure".
        // With no current goal and no remaining goals the planner injects a fallback naming ids
        // that do not exist, and the first thing to treat one as a real parent throws. An adopted
        // project has no goal by design, so it must WAIT rather than cycle into that.
        ReflectionTestUtils.setField(Run.lifecycleOf(service), "awaitingGoal", true);

        assertThat(Run.lifecycleOf(service).awaitingGoal()).isTrue();

        Run.lifecycleOf(service).goalProvided();

        assertThat(Run.lifecycleOf(service).awaitingGoal())
                .as("the goal endpoint is what releases it; nothing else should")
                .isFalse();
    }

    @Test
    @DisplayName("waiting for a goal is not the same as being refused")
    void waitingIsNotRefusal() {
        ReflectionTestUtils.setField(Run.lifecycleOf(service), "awaitingGoal", true);

        assertThat(Run.lifecycleOf(service).held())
                .as("the start succeeded and the tree is adopted; only the purpose is missing")
                .isFalse();
    }

    private static RewindService.Result performed() {
        return performed("cycle-10");
    }

    private static RewindService.Result performed(String toCycleId) {
        return performed(toCycleId, null);
    }

    /** A rewind whose point carried its cycle context — the shape every checkpoint now writes. */
    private static RewindService.Result performed(String toCycleId, CycleContextData carried) {
        return new RewindService.Result(true, toCycleId, null, CacheMode.FAITHFUL,
                12, 0, 3, 1, 20, true, List.of(), carried, carried == null ? "none" : "checkpoint");
    }

    // ---- the carried context (2026-09-14): settle FROM the restored point, not from the path backed out of ----

    @Test
    @DisplayName("an operator rewind carries the restored point's context forward, settled")
    void anOperatorRewindCarriesTheRestoredContextForward() {
        CycleContextData restored = cycle("cycle-12", "root-convergence-stall")
                .withCycleResultState(CycleResultState.STAGNATING)
                .withCriticalHeuristicStreaks(java.util.Map.of("StoreCoherenceHeuristic|Book", 2))
                .withRejectionFeedback(List.of("StoreCoherenceHeuristic: parallel store introduced"));
        when(rewinds.rewindTo(eq("cycle-12"), any(), eq("operator"), anyString()))
                .thenReturn(performed("cycle-12", restored));
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", null).withCycleResultState(CycleResultState.GOAL_FULFILLED)
                        .withCriticalHeuristicStreaks(java.util.Map.of("ScoreRegressionHeuristic", 3)));

        Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleName()).as("the next tick continues from the point returned to").isEqualTo("cycle-12");
        assertThat(after.criticalHeuristicStreaks())
                .as("the streaks are the restored point's, so a threshold one cycle away stays one cycle away")
                .containsEntry("StoreCoherenceHeuristic|Book", 2)
                .doesNotContainKey("ScoreRegressionHeuristic");
        assertThat(after.rejectionFeedback()).containsExactly("StoreCoherenceHeuristic: parallel store introduced");
        // Settled all the same: the point's own halt reason and result must not be re-processed.
        assertThat(after.pausedReason()).isNull();
        assertThat(after.cycleResultState()).isEqualTo(CycleResultState.CONTINUE);
    }

    @Test
    @DisplayName("a user pause is judged from the current context, whatever the restored point recorded")
    void aUserPauseIsJudgedFromTheCurrentContextNotTheRestoredOne() {
        CycleContextData restored = cycle("cycle-12", null).withCycleResultState(CycleResultState.CONTINUE);
        when(rewinds.rewindTo(eq("cycle-12"), any(), eq("operator"), anyString()))
                .thenReturn(performed("cycle-12", restored));
        ReflectionTestUtils.setField(Run.of(service), "context", cycle("cycle-30", "user-pause"));
        ReflectionTestUtils.setField(Run.of(service), "systemPaused", true);

        Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleName()).isEqualTo("cycle-12");
        assertThat(after.pausedReason()).isEqualTo("user-pause");
        assertThat(Run.of(service).userPaused()).isTrue();
    }

    @Test
    @DisplayName("the policy's rewind settles from the restored context too — one home")
    void thePolicysRewindCarriesTheRestoredContextForward() {
        CycleContextData restored = cycle("cycle-10", null)
                .withCriticalHeuristicStreaks(java.util.Map.of("StoreCoherenceHeuristic|Book", 2));
        when(policy.considerRewindInsteadOfHalting(anyString(), anyInt()))
                .thenReturn(Optional.of(performed("cycle-10", restored)));

        rewindBeforeHalting(
                cycle("cycle-30", "root-exhaustion").withCycleResultState(CycleResultState.GOAL_EXHAUSTED));

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleName()).isEqualTo("cycle-10");
        assertThat(after.criticalHeuristicStreaks()).containsEntry("StoreCoherenceHeuristic|Book", 2);
        assertThat(after.cycleResultState()).isEqualTo(CycleResultState.CONTINUE);
        assertThat(after.goalExhaustedReason()).isNull();
    }

    @Test
    @DisplayName("a point that carries no context falls back to settling the current one")
    void aPointWithoutAContextSettlesTheCurrentOne() {
        when(rewinds.rewindTo(eq("cycle-12"), any(), eq("operator"), anyString()))
                .thenReturn(performed("cycle-12"));
        ReflectionTestUtils.setField(Run.of(service), "context",
                cycle("cycle-30", null).withCycleResultState(CycleResultState.GOAL_FULFILLED));

        Run.of(service).rewindAsOperator("cycle-12", CacheMode.FAITHFUL);

        CycleContextData after = Run.of(service).getContext().orElseThrow();
        assertThat(after.cycleName()).isEqualTo("cycle-30");
        assertThat(after.cycleResultState()).isEqualTo(CycleResultState.CONTINUE);
    }

}
