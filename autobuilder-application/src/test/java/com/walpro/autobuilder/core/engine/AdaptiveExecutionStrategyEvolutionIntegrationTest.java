package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.testsupport.CycleStepsOf;
import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.roles.evaluation.EvaluationCoordinator;
import com.walpro.autobuilder.agent.evaluation.EvaluationInterpreter;
import com.walpro.autobuilder.agent.evaluation.EvaluationHost;
import com.walpro.autobuilder.agent.evaluation.ParsedEvaluation;
import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.agent.evaluation.score.ScoringService;
import com.walpro.autobuilder.roles.evolution.CandidateCoordinator;
import com.walpro.autobuilder.agent.evolution.EvolutionScript;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.analysis.heuristic.EvaluationHeuristic;
import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.run.analysis.NegotiationResult;
import com.walpro.autobuilder.analysis.problem.ProblemDetector;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.core.deliberation.DeliberationDecision;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.graph.evaluation.EvaluationActionRegistrar;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.build.CompileProbeService;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.evaluation.InterpretationResult;
import com.walpro.autobuilder.core.lifecycle.StepCoordinator;
/**
 * Integration-ish test for AdaptiveExecutionStrategy using agents.
 */
@ExtendWith(MockitoExtension.class)
class AdaptiveExecutionStrategyEvolutionIntegrationTest {

    private final EvolutionScript script = new EvolutionScript();
    @Mock private MutationApplier mutationApplier;
    @Mock private FingerprintService fingerprintService;
    @Mock private ProjectDiffService projectDiffService;
    @Mock private EvolutionGraphService evolutionGraphService;

    @Mock private EvaluationHost evaluationHost;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private ScoringService scoringService;

    @Mock private EvaluationInterpreter evaluationInterpreter;

    @Mock private DeliberationService deliberationService;
    private final DeliberationExecutionGate deliberationExecutionGate = new DeliberationExecutionGate();

    @Mock
    private ProblemDetector problemDetector;

    @Mock
    private HeuristicNegotiator heuristicNegotiator;
    @Mock
    private List<EvaluationHeuristic> heuristics;
    @Mock
    private EvaluationGraphFacade graphFacade;
    @Mock
    private GoalFixture goalPlannerService;
    @Mock
    private EvaluationActionRegistrar evaluationActionRegistrar;

    @Mock
    private ExecutionEligibilityExplainer executionEligibilityExplainer;

    @Mock
    private MutationSnapshotService mutationSnapshotService;

    @Mock
    private CompileProbeService compileProbeService;

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path probeRoot;

    @Test
    void runCycle_executesEvolutionAndevaluationAdapters_andUpdatesContext() throws Exception {
        // --- real execution agents (the whole point of the refactor) -----------------
        CandidateCoordinator evoExecAgent = new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph,
                mutationApplier,
                fingerprintService,
                projectDiffService,
                evolutionGraphService,
                graphFacade,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService),
                new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath()
        );

        // If you have an EvaluationExecutionAgent in your refactor, use it here.
        // Replace ctor args with the ones you actually have.
        com.walpro.autobuilder.build.ProbeWorkspaces.serveEmpty(compileProbeService, probeRoot);
        lenient().when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("disabled in test"), null));
        var evalExecAgent = new EvaluationCoordinator(
                evaluationHost,
                scoringService,
                evaluationInterpreter,
                problemDetector,
                heuristicNegotiator,
                heuristics,
                graphFacade,
                evaluationActionRegistrar,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.requirements(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                compileProbeService, com.walpro.autobuilder.testsupport.JournalStandIns.followsTheProposal()
        );

        CycleSteps engine = CycleStepsOf.strategy(List.of(evoExecAgent, evalExecAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        // --- context ---------------------------------------------------------------
        ProjectDiffResult initialDiff = new ProjectDiffResult(
                null,
                Map.of("src/main/java/App.java", "changed"),
                Set.of()
        );

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("build/out")
                .previousOutput(Map.of())
                .projectDiff(initialDiff)
                .currentGoalId("goal-root")
                .currentSubGoalId("subgoal-impl")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.8, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evaluation", 0.8, 0.05, "test"));

        EvolutionOutcome evolutionOutcome = new EvolutionOutcome(
                List.of(new com.walpro.autobuilder.run.evolution.FileMutation("src/main/java/App.java", "class App {}")),
                List.of(),
                "stub-evolution",
                "#raw-evolution"
        );

        script.answers(evolutionOutcome);

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");

        Path outPath = Path.of("build/out");
        when(mutationApplier.resolveOutputPath()).thenReturn(outPath);
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));

        ProjectDiffResult diffResult = new ProjectDiffResult(
                null,
                Map.of("src/main/java/App.java", "changed"),
                Set.of()
        );
        // adjust arg order if your computeDiff signature is (current, previous) etc.
        when(projectDiffService.computeDiff(any(), any(), any())).thenReturn(diffResult);

        // --- evaluation stubs ------------------------------------------------------
        EvaluationOutcome evalOutcome = new EvaluationOutcome(
                0.9,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "Looks good.",
                null
        );
        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(evalOutcome, java.util.List.of()));

        when(heuristicNegotiator.negotiate(any(CycleContextData.class), any(EvaluationOutcome.class), any()))
                .thenAnswer(inv -> new NegotiationResult(inv.getArgument(1, EvaluationOutcome.class), List.of(), List.of()));

        InterpretationResult interpretation =
                mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), nullable(Double.class), anyBoolean()))
                .thenReturn(interpretation);

        // --- deliberation ----------------------------------------------------------
        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(),
                        DeliberationResult.noop("test")
                ));

        when(executionEligibilityExplainer.canExecute(any(), any())).thenReturn(true);

        // --- act -------------------------------------------------------------------
        CycleContextData result = engine.runCycle(context);

        // --- assert: both subsystems were invoked ----------------------------------
        assertThat(script.times(false)).isPositive();
        verify(evaluationHost, atLeastOnce()).evaluate(any(CycleContextData.class));

        assertThat(result).isNotNull();
        assertThat(result.evolutionOutcome()).isEqualTo(evolutionOutcome);
        assertThat(result.projectDiff()).isEqualTo(diffResult);
        assertThat(result.evaluationOutcome()).isEqualTo(evalOutcome);

        // If your EvolutionExecutionAgent sets this like the old coordinator did:
        assertThat(result.lastEvolutionFingerprint()).isEqualTo("fp-1");

        // If your agent sets EVOLUTION_OCCURRED on changes, keep this assertion.
        // Otherwise: remove it (or assert whatever your new contract is).
        assertThat(DerivedFacts.evolutionOccurred(result)).isTrue();
    }

    @Test
    void runCycle_whenEvolutionBlockedByEligibility_doesNotExecuteEvolutionEvenIfRoleSignalPresent() throws Exception {
        CandidateCoordinator evoExecAgent = spy(new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph,
                mutationApplier,
                fingerprintService,
                projectDiffService,
                evolutionGraphService,
                graphFacade,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService),
                new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath()
        ));

        CycleSteps engine = CycleStepsOf.strategy(List.of(evoExecAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-1")
                .currentGoalId("goal-root")
                .currentSubGoalId("sub-1")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.0, "test"));

        when(deliberationService.deliberate(any(CycleContextData.class)))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));

        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(false);

        engine.runCycle(context);

        verify(evoExecAgent, never()).carryOut(any());
    }

    // T1-DI: once evolution+evaluation produce ACCEPTED within a cycle's fitness-ranked pass,
    // the updated context (mutationState=ACCEPTED) must be visible to IntegrationCoordinator later in the
    // SAME pass, so merge can execute in the same cycle rather than waiting a cycle.

    @Test
    void runCycle_evolutionThenEvaluationAccepted_mergeAgentExecutesInSameFitnessRankedPass() throws Exception {
        CandidateCoordinator evoAgent = new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph,
                mutationApplier,
                fingerprintService,
                projectDiffService,
                evolutionGraphService,
                graphFacade,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService),
                new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath()
        );

        com.walpro.autobuilder.build.ProbeWorkspaces.serveEmpty(compileProbeService, probeRoot);
        lenient().when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("disabled in test"), null));
        EvaluationCoordinator evalAgent = new EvaluationCoordinator(
                evaluationHost,
                scoringService,
                evaluationInterpreter,
                problemDetector,
                heuristicNegotiator,
                heuristics,
                graphFacade,
                evaluationActionRegistrar,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.requirements(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                compileProbeService, com.walpro.autobuilder.testsupport.JournalStandIns.followsTheProposal()
        );

        StepCoordinator mergeAgent = mock(StepCoordinator.class);
        when(mergeAgent.capability()).thenReturn("merge");
        when(mergeAgent.carryOut(any())).thenAnswer(inv ->
                inv.<CycleContextData>getArgument(0).withMerged(true));

        CycleSteps engine = CycleStepsOf.strategy(List.of(evoAgent, evalAgent, mergeAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        ProjectDiffResult diff = new ProjectDiffResult(null, Map.of("src/App.java", "changed"), Set.of());

        // Signal strengths order the fitness pass evolution -> evaluation -> merge, so merge is
        // checked last and sees the ACCEPTED state evaluation just produced earlier in this pass.
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-fitness")
                .outputPath("build/out")
                .previousOutput(Map.of())
                .projectDiff(diff)
                .currentGoalId("goal-root")
                .currentSubGoalId("sub-impl")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.9, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evaluation", 0.8, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("merge", 0.1, 0.05, "test"));

        EvolutionOutcome evolutionOutcome = new EvolutionOutcome(
                List.of(new com.walpro.autobuilder.run.evolution.FileMutation("src/App.java", "class App {}")),
                List.of(),
                "stub-evolution",
                "#raw"
        );
        script.answers(evolutionOutcome);
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-fitness");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        doNothing().when(mutationApplier).applyRegularMutations(any());
        when(projectDiffService.computeDiff(any(), any(), any())).thenReturn(diff);

        EvaluationOutcome evalOutcome = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(evalOutcome, List.of()));
        when(heuristicNegotiator.negotiate(any(), any(), any()))
                .thenAnswer(inv -> new NegotiationResult(inv.getArgument(1, EvaluationOutcome.class), List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        when(deliberationService.deliberate(any()))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));

        // evolution + evaluation always executable; merge eligible after ACCEPTED context propagates
        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(true);
        when(executionEligibilityExplainer.canExecute(eq("evaluation"), any())).thenReturn(true);
        when(executionEligibilityExplainer.canExecute(eq("merge"), argThat(
                ctx -> ((CycleContextData) ctx).mutationState() == MutationAcceptanceState.ACCEPTED)))
                .thenReturn(true);

        CycleContextData result = engine.runCycle(context);

        verify(mergeAgent).carryOut(any());
        assertThat(result.merged()).isTrue();
    }

    // T1-DK: an agent blocked by canExecute=false in the fitness-ranked pass gets a second chance
    // once earlier agents have updated the context. Here evaluation is always ranked first (high
    // ROLE_EVALUATION signal), blocked at ranking time, then unblocked when evolution runs.
    @Test
    void runCycle_agentBlockedByCanExecute_runsInSecondPassAfterContextIsUpdated() throws Exception {
        StepCoordinator evoAgent = mock(StepCoordinator.class);
        when(evoAgent.capability()).thenReturn("evolution");
        when(evoAgent.carryOut(any())).thenAnswer(inv ->
                inv.<CycleContextData>getArgument(0).withEvolutionRanThisCycle(true));

        StepCoordinator evalAgent = mock(StepCoordinator.class);
        when(evalAgent.capability()).thenReturn("evaluation");
        when(evalAgent.carryOut(any())).thenAnswer(inv -> inv.getArgument(0));

        CycleSteps engine = CycleStepsOf.strategy(List.of(evoAgent, evalAgent),
                new AdaptiveExecutionStrategy(deliberationService, deliberationExecutionGate, executionEligibilityExplainer, SignalAgings.plain()), executionEligibilityExplainer);

        // ROLE_EVALUATION >> ROLE_EVOLUTION so evaluation always ranks first and gets blocked first.
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-dk")
                .currentGoalId("goal-root")
                .currentSubGoalId("sub-impl")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evaluation", 5.0, 0.05, "test"))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 0.1, 0.05, "test"));

        when(deliberationService.deliberate(any()))
                .thenAnswer(inv -> new DeliberationDecision(inv.<com.walpro.autobuilder.run.StrategyView>getArgument(0).signals(), DeliberationResult.noop("test")));

        when(executionEligibilityExplainer.canExecute(eq("evolution"), any())).thenReturn(true);
        when(executionEligibilityExplainer.canExecute(eq("evaluation"), any()))
                .thenAnswer(inv -> inv.<CycleContextData>getArgument(1).evolutionRanThisCycle());

        engine.runCycle(context);

        verify(evoAgent).carryOut(any());
        verify(evalAgent).carryOut(any());
    }
}
