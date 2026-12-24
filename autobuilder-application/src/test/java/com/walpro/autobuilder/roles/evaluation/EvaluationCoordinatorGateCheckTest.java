package com.walpro.autobuilder.roles.evaluation;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.agent.evaluation.score.ScoringService;
import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.analysis.problem.ProblemDetector;
import com.walpro.autobuilder.run.analysis.HeuristicOpinion;
import com.walpro.autobuilder.run.analysis.NegotiationResult;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeService;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.evaluation.EvaluationActionRegistrar;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.agent.evaluation.EvaluationHost;
import com.walpro.autobuilder.agent.evaluation.EvaluationInterpreter;
/**
 * T4-CC: decisive gate acceptance on gate-born blocker subgoals. Fixture shape replays the
 * 2026-07-16 fatal evaluation: a packaging-born {@code [BUILD_FIX]} subgoal, a staged
 * compile-clean candidate that creates the missing main class, and an LLM REJECTED assessment
 * with a hallucinated rationale — the originating gate's result must take precedence over the assessment.
 */
@ExtendWith(MockitoExtension.class)
class EvaluationCoordinatorGateCheckTest {

    @Mock private EvaluationHost evaluationHost;
    @Mock private ScoringService scoringService;
    @Mock private EvaluationInterpreter evaluationInterpreter;
    @Mock private ProblemDetector problemDetector;
    @Mock private HeuristicNegotiator heuristicNegotiator;
    @Mock private EvaluationGraphFacade graphFacade;
    @Mock private EvaluationActionRegistrar evaluationActionRegistrar;
    @Mock private GoalFixture goalPlannerService;
    @Mock private MutationSnapshotService mutationSnapshotService;
    @Mock private CompileProbeService compileProbeService;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path probeRoot;
    @Mock private PackageGate packageGate;
    @Mock private BootGate bootGate;
    @Mock private TestRunGate testRunGate;

    private EvaluationCoordinator agent;

    @BeforeEach
    void setUp() {
        com.walpro.autobuilder.build.ProbeWorkspaces.serveEmpty(compileProbeService, probeRoot);
        agent = new EvaluationCoordinator(
                evaluationHost, scoringService, evaluationInterpreter, problemDetector,
                heuristicNegotiator, List.of(), graphFacade, evaluationActionRegistrar,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.requirements(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService), compileProbeService, com.walpro.autobuilder.testsupport.JournalStandIns.followsTheProposal());
        agent.setPackageGate(packageGate);
        agent.setBootGate(bootGate);
        agent.setTestRunGate(testRunGate);
    }

    private com.walpro.autobuilder.build.CompileProbeWorkspace workspace() {
        try {
            return com.walpro.autobuilder.build.ProbeWorkspaces.empty(probeRoot);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static PackageGate.PackageObservation packaged(Optional<String> blocker) {
        return new PackageGate.PackageObservation(BuildResult.COMPILE_OK, blocker, false);
    }

    private static CycleContextData contextOnBlocker(String subGoalId, BuildResult probeResult) {
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-t4cc")
                .build()
                .withCurrentSubGoalId(subGoalId);
        return probeResult == null ? ctx
                : ctx.withLastProbeOutcome(new BuildOutcome(probeResult, "", 0L, "", "cycle-t4cc"));
    }

    /** The 2026-07-16 15:19:05 assessment, verbatim shape. */
    private static EvaluationOutcome hallucinatedRejection() {
        return new EvaluationOutcome(0.35, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING,
                "The change does not address the core build issue preventing the application from packaging; "
                        + "the main class is present but the build system cannot locate it.", null);
    }

    private static NegotiationResult noOverrides(EvaluationOutcome outcome) {
        return new NegotiationResult(outcome, List.of(), List.of());
    }

    @Test
    void packagingBornBlocker_gatePasses_keepsRejectionAndGoalProgress() {
        when(goalPlannerService.getGoalById("goal-blocker")).thenReturn(raisedBy("goal-blocker", BlockerTypes.GATE_PACKAGE));
        when(packageGate.observePackageableIn(any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle())))).thenReturn(packaged(Optional.empty()));
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result).isSameAs(rejected);
        verify(packageGate).observePackageableIn(any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle())));
    }

    /** T6-T: the gate's pass records the item's criteria as met, so a model's unmet mark cannot veto its closure. */
    @Test
    void aGatePass_recordsTheItemsCriteriaAsMet() {
        CycleContextData ctx = CycleContextData.builder().cycleName("cycle-t4cc")
                .currentSubGoalCriteria(List.of("The project packages without build errors", "It starts"))
                .build().withCumulativeCriteriaStatus(java.util.Map.of(1, false));

        CycleContextData met = EvaluationCoordinator.criteriaMetByGate(ctx);

        assertThat(met.cumulativeCriteriaStatus()).containsEntry(1, true).containsEntry(2, true);
        assertThat(met.criteriaAssessments()).hasSize(2).allMatch(a -> a.contains("\u2713"));
    }

    @Test
    void gateStillFailing_keepsTheReject_butCarriesTheGateOutputAsTheReason() {
        when(goalPlannerService.getGoalById("goal-blocker")).thenReturn(raisedBy("goal-blocker", BlockerTypes.GATE_PACKAGE));
        when(packageGate.observePackageableIn(any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle()))))
                .thenReturn(packaged(Optional.of("[ERROR] Unable to find main class")));
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.feedbackMessage())
                .contains("package-gate still failing")
                .contains("Unable to find main class");
    }

    @Test
    void criticalHeuristicFinding_keepsItsDecision_gateNeverConsulted() {
        // A deterministic defect finding (e.g. StoreCoherenceHeuristic) reports a different
        // defect class than the gate measures — the gate must not supersede it.
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();
        NegotiationResult withCritical = new NegotiationResult(rejected,
                List.of(HeuristicOpinion.of("StoreCoherenceHeuristic", 0.9,
                        MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "parallel store introduced")),
                List.of());

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, withCritical, rejected, workspace());

        assertThat(result).isSameAs(rejected);
        verifyNoInteractions(packageGate, bootGate, testRunGate);
    }

    @Test
    void nonGateBornSubgoal_isUntouched() {
        when(goalPlannerService.getGoalById("goal-plain")).thenReturn(raisedBy("goal-plain", null));
        CycleContextData ctx = contextOnBlocker("goal-plain", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result).isSameAs(rejected);
        verifyNoInteractions(packageGate, bootGate, testRunGate);
    }

    @Test
    void probeNotGreen_gateNeverConsulted() {
        lenient().when(goalPlannerService.getGoalById("goal-blocker")).thenReturn(raisedBy("goal-blocker", BlockerTypes.GATE_PACKAGE));
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_ERROR);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result).isSameAs(rejected);
        verifyNoInteractions(packageGate, bootGate, testRunGate);
    }

    @Test
    void acceptedAssessment_neverFlippedOnGateFailure_incrementalFixesStillLand() {
        // The T4-BP-4 validation run succeeded through 8 consecutive gate refusals precisely
        // because partial fixes kept merging — a gate failure must not undo an LLM accept.
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_OK);
        EvaluationOutcome accepted = new EvaluationOutcome(0.8, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING, "ok", null);

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(accepted), accepted, workspace());

        assertThat(result).isSameAs(accepted);
        verifyNoInteractions(packageGate, bootGate, testRunGate);
    }

    @Test
    void bootGate_usesRootSpecText_andFlipsOnPass() {
        when(goalPlannerService.getGoalById("goal-boot")).thenReturn(raisedBy("goal-boot", BlockerTypes.GATE_BOOT));
        var root = new com.walpro.autobuilder.run.goal.GoalEntity();
        root.setDescription("Evolve the app; expose GET /books");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        // T4-CU: this re-run is the boot-gate invocation that actually fires in the field, so it
        // must hand over the behavioural requirements. Calling the two-arg form passed an empty
        // list and the criterion probes were skipped on every boot-gate run for nine runs —
        // criterion_probe_runs=0 throughout, including the run that ended at a verified 23/23.
        List<String> requirements = List.of("GET /books returns HTTP 200 with a JSON array");
        when(goalPlannerService.specBoundBehaviouralCriteria()).thenReturn(requirements);
        when(packageGate.isLive()).thenReturn(true);
        when(packageGate.observePackageableIn(any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle())))).thenReturn(packaged(Optional.empty()));
        when(bootGate.observeCandidate(any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle())), any(), any())).thenReturn(
                new BootGate.BootObservation(true, List.of(), List.of(), 0L, Optional.empty()));
        CycleContextData ctx = contextOnBlocker("goal-boot", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        verify(bootGate).observeCandidate(
                any(), org.mockito.ArgumentMatchers.argThat(scope -> "cycle-t4cc".equals(scope.cycle())), eq("Evolve the app; expose GET /books"), eq(requirements));
    }

    @Test
    void gateBeanAbsent_fallsBackToTheNegotiatedOutcome() {
        agent.setPackageGate(null);
        when(goalPlannerService.getGoalById("goal-blocker")).thenReturn(raisedBy("goal-blocker", BlockerTypes.GATE_PACKAGE));
        CycleContextData ctx = contextOnBlocker("goal-blocker", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result).isSameAs(rejected);
    }

    @Test
    void gateThrowing_fallsBackToTheNegotiatedOutcome() {
        when(goalPlannerService.getGoalById("goal-test")).thenReturn(raisedBy("goal-test", BlockerTypes.GATE_TEST));
        var root = new com.walpro.autobuilder.run.goal.GoalEntity();
        root.setDescription("plain spec");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(testRunGate.runOnCandidate(any(), org.mockito.ArgumentMatchers.argThat(s -> s.cycle().equals("cycle-t4cc")), anyBoolean()))
                .thenThrow(new IllegalStateException("gate exploded"));
        CycleContextData ctx = contextOnBlocker("goal-test", BuildResult.COMPILE_OK);
        EvaluationOutcome rejected = hallucinatedRejection();

        EvaluationOutcome result = agent.applyOriginatingGateCheck(ctx, noOverrides(rejected), rejected, workspace());

        assertThat(result).isSameAs(rejected);
    }

    /** A work item the gate {@code gate} raised (none when null). */
    private static com.walpro.autobuilder.run.goal.GoalEntity raisedBy(String id, String gate) {
        var goal = new com.walpro.autobuilder.run.goal.GoalEntity(id, "work item", "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(goal,
                com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, gate);
        return goal;
    }
}
