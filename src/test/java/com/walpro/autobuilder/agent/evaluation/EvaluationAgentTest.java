package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.agent.evaluation.EvaluationInterpreter.InterpretationResult;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.agent.evaluation.score.ScoringService;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.build.BlockerTypes;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.analysis.diff.ProjectDiffResult;
import com.walpro.autobuilder.analysis.heuristic.EvaluationHeuristic;
import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.analysis.heuristic.NegotiationResult;
import com.walpro.autobuilder.analysis.problem.ProblemContext;
import com.walpro.autobuilder.analysis.problem.ProblemDetector;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.evaluation.EvaluationActionRegistrar;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EvaluationAgentTest {

    @Mock private EvaluationHost evaluationHost;
    @Mock(answer = org.mockito.Answers.RETURNS_DEEP_STUBS) private ScoringService scoringService;
    @Mock private EvaluationInterpreter evaluationInterpreter;
    @Mock private ProblemDetector problemDetector;

    @Mock private HeuristicNegotiator heuristicNegotiator;
    @Mock private EvaluationGraphFacade graphFacade;
    @Mock private EvaluationActionRegistrar evaluationActionRegistrar;
    @Mock private GoalPlannerService goalPlannerService;
    @Mock private MutationSnapshotService mutationSnapshotService;
    @Mock private CompileProbeService compileProbeService;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path probeRoot;

    @BeforeEach
    void stubProbe() {
        com.walpro.autobuilder.core.build.ProbeWorkspaces.serveEmpty(compileProbeService, probeRoot);
        // T1-EC: default stub — probe skipped so existing tests exercise the LLM path unchanged.
        lenient().when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("disabled in test"), null));
    }

    // --- helpers -------------------------------------------------------------

    private EvaluationAgent newAgent(List<EvaluationHeuristic> heuristics) {
        return new EvaluationAgent(
                evaluationHost,
                scoringService,
                evaluationInterpreter,
                problemDetector,
                heuristicNegotiator,
                heuristics,
                graphFacade,
                evaluationActionRegistrar,
                goalPlannerService,
                mutationSnapshotService,
                compileProbeService
        );
    }

    private CycleContextData baseContext() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(
                        null,
                        Map.of("src/Main.java", "changed"),
                        Set.of()
                ))
                .previousOutput(Map.of())
                .build();
    }

    @Test
    void execute_prefersCurrentSubGoalIdWhenPresent() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.9,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "ok",
                null
        );

        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());

        // negotiation returns final outcome (often equals raw)
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList())).thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interpretation);

        agent.execute(ctx);

        ArgumentCaptor<String> goalIdCaptor = ArgumentCaptor.forClass(String.class);
        verify(scoringService).computeScores(
                eq("cycle-1"),
                goalIdCaptor.capture(),
                anyMap(),
                anyMap(),
                anySet()
        );

        assertThat(goalIdCaptor.getValue()).isEqualTo("sub-1");
    }

    @Test
    void execute_skipsMetaStepWhenEmptyDiffAndCriteriaSettled() {
        // T5-J: no changed/deleted files this cycle and no unbanked criteria — the evaluator would
        // rubber-stamp already-settled code and emit a phantom mutation_scored{mutationId:null}.
        // The meta-step is skipped: no scoring, no LLM call.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of(), Set.of()))
                .previousOutput(Map.of("src/Main.java", "unchanged"))
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        assertThat(result).isEqualTo(ctx);
        verify(scoringService, never()).computeScores(any(), any(), anyMap(), anyMap(), anySet());
        verify(evaluationHost, never()).evaluate(any());
    }

    @Test
    void execute_skipOnEmptyDiff_settlesThePendingFingerprint() {
        // T5-J follow-up (2026-07-16 evening run): evolution re-created an already-landed file
        // byte-identically → genuinely empty diff → skip. But the skip left the candidate
        // fingerprint un-evaluated, so the deliberation rule "candidate pending evaluation"
        // pinned mode=EVALUATE with evaluation-only windows for ~55 cycles until the T4-I brake
        // (the pre-T5-J phantom evaluation had settled the fingerprint as a side effect).
        // The skip must record the candidate as evaluated — an empty diff IS the evaluation.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of(), Set.of()))
                .previousOutput(Map.of("src/Main.java", "unchanged"))
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-identical-rewrite")
                .lastEvaluatedEvolutionFingerprint("fp-older")
                .build();

        CycleContextData result = agent.execute(ctx);

        assertThat(result.lastEvaluatedEvolutionFingerprint()).isEqualTo("fp-identical-rewrite");
        verify(evaluationHost, never()).evaluate(any());
    }

    @Test
    void execute_stillEvaluatesEmptyDiffWhenCriteriaUnbanked() {
        // T5-J / T3-BR: even with an empty diff, if the fingerprint repeats while defined criteria
        // are not all banked, the evaluator MUST re-run to bank them (enabling T3-BL). The skip
        // guard is exempt for this case.
        EvaluationAgent agent = newAgent(List.of());

        when(goalPlannerService.hasAcceptanceCriteria("sub-1")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("sub-1")).thenReturn(false);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of(), Set.of()))
                .previousOutput(Map.of("src/Main.java", "unchanged"))
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-1")
                .lastEvaluatedEvolutionFingerprint("fp-1")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.7, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);
        when(evaluationHost.evaluate(any(CycleContextData.class)))
                .thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interpretation);

        agent.execute(ctx);

        verify(evaluationHost).evaluate(any(CycleContextData.class));
    }

    @Test
    void execute_fallsBackToCurrentGoalIdWhenNoSubGoal() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId(null)
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.8,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "ok",
                null
        );

        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList())).thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interpretation);

        agent.execute(ctx);

        ArgumentCaptor<String> goalIdCaptor = ArgumentCaptor.forClass(String.class);
        verify(scoringService).computeScores(
                eq("cycle-1"),
                goalIdCaptor.capture(),
                anyMap(),
                anyMap(),
                anySet()
        );

        assertThat(goalIdCaptor.getValue()).isEqualTo("goal-1");
    }

    @Test
    void execute_criteriaAssessments_propagatedToContext() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.7,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "partial",
                null
        );

        List<String> assessments = List.of("[1] \u2713 criterion one", "[2] \u2717 criterion two \u2014 not done");
        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, assessments));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList())).thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interpretation);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.criteriaAssessments()).isEqualTo(assessments);
    }

    @Test
    void execute_criteriaAssessments_clearedWhenLLMOmitsCriteriaCheck() {
        // Stale ✓ assessments from prior cycle must be cleared when LLM returns no CriteriaCheck lines.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .criteriaAssessments(List.of("[1] \u2713 stale criterion from prior cycle"))
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.4, MutationAcceptanceState.REJECTED, GoalProgressState.PROGRESSING, "rejected", null);

        when(evaluationHost.evaluate(any(CycleContextData.class)))
                .thenReturn(new ParsedEvaluation(raw, List.of())); // LLM omits CriteriaCheck
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(false);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interpretation);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.criteriaAssessments()).isEmpty();
    }

    // T1-BG: cumulative criteria status tests

    @Test
    void execute_cumulativeCriteriaStatus_passedCriterionNeverReverts() {
        // Criterion 1 passed last cycle (cumulative=true). This cycle LLM says [1] ✗.
        // The cumulative map must retain true for index 1.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .cumulativeCriteriaStatus(new java.util.HashMap<>(Map.of(1, true)))
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(0.7, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING, "partial", null);

        List<String> assessments = List.of("[1] \u2717 criterion one \u2014 regressed", "[2] \u2713 criterion two");
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, assessments));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.cumulativeCriteriaStatus()).containsEntry(1, true);   // not overwritten by ✗
        assertThat(result.cumulativeCriteriaStatus()).containsEntry(2, true);   // new pass recorded
    }

    @Test
    void execute_cumulativeCriteriaStatus_newPassIsRecorded() {
        // No prior cumulative map. LLM says [1] ✓ and [2] ✗. Map is created fresh.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(0.7, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING, "ok", null);

        List<String> assessments = List.of("[1] \u2713 criterion one", "[2] \u2717 criterion two \u2014 missing");
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, assessments));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.cumulativeCriteriaStatus()).containsEntry(1, true);
        assertThat(result.cumulativeCriteriaStatus()).containsEntry(2, false);
    }

    @Test
    void execute_partialCriteria_banksPassAndAllowsAccepted() {
        // T1-BN: with T2-BM removed, a partial-pass mutation (criterion [1] ✓, [2] ✗) is no longer vetoed.
        // The LLM outcome (ACCEPTED) passes through; criteria are still banked in cumulativeCriteriaStatus.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .currentSubGoalCriteria(List.of("criterion one", "criterion two"))
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(0.7, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING, "partial", null);

        List<String> assessments = List.of("[1] \u2713 criterion one", "[2] \u2717 criterion two \u2014 missing");
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, assessments));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(eq(raw), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.evaluationOutcome().mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.cumulativeCriteriaStatus()).containsEntry(1, true);
        assertThat(result.cumulativeCriteriaStatus()).containsEntry(2, false);
    }

    @Test
    void execute_propagatesFinalOutcome_storesInterpretation_andCallsGraphAndRegistrar() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-123")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.9,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "Looks good.",
                null
        );

        EvaluationOutcome negotiated = new EvaluationOutcome(
                0.88,
                MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING,
                "Final",
                null
        );

        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList())).thenReturn(new NegotiationResult(negotiated, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(evaluationInterpreter.interpret(eq(negotiated), anyDouble(), anyBoolean())).thenReturn(interpretation);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.evaluationOutcome()).isEqualTo(negotiated);
        assertThat(result.evaluationInterpretation()).isEqualTo(interpretation);

        // Recorded from inside the evaluation, where the context still carries the workspace's empty suite.
        verify(graphFacade).recordEvaluation(
                org.mockito.ArgumentMatchers.argThat(c -> c.withCandidateTestSuite(null).equals(result)), eq(negotiated));
        verify(evaluationActionRegistrar).registerEvaluation(anyString(),
                org.mockito.ArgumentMatchers.argThat(c -> c.withCandidateTestSuite(null).equals(result)),
                any(NegotiationResult.class));
    }

    // -- T4-MG: one verdict -------------------------------------------------------------------------------------

    /** The evaluation proposes ACCEPTED on a built candidate; the merge follows the journal, and the journal says no. */
    private CycleContextData evaluatedUnderJournal(EvaluationAgent agent, CompileProbeService.ProbeResult probe,
                                                   com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver.JournalVerdict journal) {
        EvaluationOutcome raw = new EvaluationOutcome(
                0.87, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "the model accepts", null);
        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenAnswer(call -> {
            EvaluationOutcome o = call.getArgument(0);
            return new InterpretationResult(o.score(), 0.0, 0.0, o.mutationState() == MutationAcceptanceState.ACCEPTED,
                    o.mutationState(), false, o.goalProgress());
        });
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(probe);
        var observer = mock(com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver.class);
        when(observer.recordDecision(any(), any(), any(), any(), anyList(), any(), any(), any())).thenReturn(journal);
        var merge = mock(com.walpro.autobuilder.core.service.merge.FileVariantCollector.class);
        when(merge.selectsJournalCandidates()).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(agent, "kernelEvaluationObserver", observer);
        org.springframework.test.util.ReflectionTestUtils.setField(agent, "mergeCandidates", merge);
        return agent.execute(baseContext().toBuilder().currentGoalId("goal-123").build());
    }

    private static CompileProbeService.ProbeResult built() {
        return new CompileProbeService.ProbeResult(new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "p"),
                new com.walpro.autobuilder.core.merge.MergeRollbackPoint("p", Map.of("src/Main.java", "before"), Set.of()));
    }

    @Test
    void aJournalRefusal_isTheVerdictEveryReaderSees_notOnlyTheMerge() {
        var journal = new com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver.JournalVerdict(
                false, List.of("Recorded votes and gate evidence do not support acceptance"));

        CycleContextData result = evaluatedUnderJournal(newAgent(List.of()), built(), journal);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.evaluationOutcome().mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.evaluationInterpretation().mutationState())
                .as("the interpretation is made of the verdict, not of the proposal").isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.hasWindow("merge")).isFalse();
        assertThat(result.rejectionFeedback()).as("the refusal is relayed like any rejection")
                .anySatisfy(reason -> assertThat(reason).contains("do not support acceptance"));
        verify(evaluationInterpreter, never()).interpret(
                org.mockito.ArgumentMatchers.argThat(o -> o.mutationState() == MutationAcceptanceState.ACCEPTED),
                any(), anyBoolean());
    }

    /**
     * T2-FQ (a), run 2026-12-07_16-51-43: the rejected move's evaluator recommended "Restore LibraryApplication.java
     * immediately"; kept stand-alone it read to the planner as the tree's state. After a verdict that is not an
     * acceptance the recommendation is not kept -- it travels, framed, in the rejection reasons.
     */
    @Test
    void aRefusedCandidatesAdvice_isNotLeftAsTheRecommendation_butTravelsAsARejectionReason() {
        EvaluationOutcome raw = new EvaluationOutcome(0.05, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING,
                "Critical regression: Deletion of the Spring Boot entry point", "Restore LibraryApplication.java immediately.");
        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList())).thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenAnswer(call -> {
            EvaluationOutcome o = call.getArgument(0);
            return new InterpretationResult(o.score(), 0.0, 0.0, false, o.mutationState(), false, o.goalProgress());
        });

        CycleContextData result = newAgent(List.of()).execute(baseContext().toBuilder()
                .currentGoalId("goal-123").recommendation("advice from an earlier cycle").build());

        assertThat(result.recommendation()).isNull();
        assertThat(result.rejectionFeedback()).anySatisfy(r -> assertThat(r).contains("Restore LibraryApplication.java"));
    }

    /** T2-FQ (b): the problems a candidate's own findings opened are resolved with a candidate that was not merged. */
    @Test
    void theProblemsARejectedCandidateOpened_areResolvedWithIt() {
        var earlier = problem("p-earlier", "cycle-0", "source:heuristic");
        var fromCandidate = problem("p-critical-delete", "cycle-1", "source:heuristic");
        var fromOutcome = problem("p-eval", "cycle-1", "source:evaluation");
        var before = new ProblemContext(List.of(earlier), List.of());
        var now = new ProblemContext(List.of(earlier, fromCandidate, fromOutcome), List.of());

        var after = EvaluationAgent.withoutCandidateFindings(now, before, "cycle-1");

        assertThat(after.open()).extracting(com.walpro.autobuilder.analysis.problem.ProblemEntry::id)
                .containsExactlyInAnyOrder("p-earlier", "p-eval");
        assertThat(after.resolved()).extracting(com.walpro.autobuilder.analysis.problem.ProblemEntry::id)
                .contains("p-critical-delete");
    }

    private static com.walpro.autobuilder.analysis.problem.ProblemEntry problem(String id, String cycle, String source) {
        return new com.walpro.autobuilder.analysis.problem.ProblemEntry(id,
                com.walpro.autobuilder.analysis.problem.ProblemStatus.OPEN,
                com.walpro.autobuilder.analysis.problem.ProblemSeverity.BLOCKER, "Heuristic: critical-delete", "d",
                Set.of("critical-delete", source), "goal-123", null, cycle, cycle,
                java.time.Instant.now(), java.time.Instant.now(), List.of(), List.of());
    }

    @Test
    void aJournalAcceptance_isTheVerdict() {
        var journal = new com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver.JournalVerdict(true, List.of());

        CycleContextData result = evaluatedUnderJournal(newAgent(List.of()), built(), journal);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.hasWindow("merge")).isTrue();
        assertThat(result.rejectionFeedback()).isNullOrEmpty();
    }

    @Test
    void nothingBuilt_isNoVerdictOnACandidate_neitherAcceptedNorARejectionToRelay() {
        var journal = new com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver.JournalVerdict(
                false, List.of("no evidence could be recorded for the candidate (NO_FRESH_PROBE)"));

        CycleContextData result = evaluatedUnderJournal(newAgent(List.of()),
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("no changed files"), null), journal);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.NOT_EVALUATED);
        assertThat(result.hasWindow("merge")).isFalse();
        assertThat(result.rejectionFeedback()).isNullOrEmpty();
    }

    // T1-DC: EvaluationAgent now writes mutationState/goalProgress to the context directly
    // and emits ROLE_MERGE on ACCEPTED, so same-cycle agents (planner, merge) see fresh state.

    @Test
    void execute_writesMutationStateAndGoalProgress_andEmitsRoleMergeOnAccepted() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-123")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);
        EvaluationOutcome negotiated = new EvaluationOutcome(
                0.88, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "final", null);

        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(negotiated, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(interpretation.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(eq(negotiated), anyDouble(), anyBoolean())).thenReturn(interpretation);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.goalProgress()).isEqualTo(GoalProgressState.PROGRESSING);
        assertThat(result.hasWindow("merge")).isTrue();
    }

    @Test
    void isolatedEvaluationKeepsLiveOutputAndMakesAcceptedRepairsAvailableForSameCycleMerge(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path project
    ) throws Exception {
        var agent = newAgent(List.of());
        var files = new com.walpro.autobuilder.core.service.FileService(
                project.toString(), new com.fasterxml.jackson.databind.ObjectMapper());
        var build = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        var injector = mock(com.walpro.autobuilder.core.build.inject.CompileFixInjector.class);
        var realProbe = new CompileProbeService(files, new com.walpro.autobuilder.core.merge.MergeRollbackService(),
                build, injector, new com.walpro.autobuilder.core.build.PackageFragmentationCheck(files));
        files.writeFile("output/src/Main.java", "class Main {}");
        files.writeFile("mutations/cycle-1/src/Main.java", "class Main { Missing field; }");
        var context = baseContext().withOutputPath("output").withEvolutionRanThisCycle(true)
                .withEvolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/Main.java", "class Main { Missing field; }")),
                        List.of(), "candidate", ""));
        when(compileProbeService.openWorkspace(any())).thenAnswer(call -> realProbe.openWorkspace(call.getArgument(0)));
        when(compileProbeService.probeInWorkspace(any(), any(), eq(true)))
                .thenAnswer(call -> realProbe.probeInWorkspace(call.getArgument(0), call.getArgument(1), true));
        doAnswer(call -> {
            realProbe.stageAcceptedRepairs(call.getArgument(0), call.getArgument(1), call.getArgument(2));
            return null;
        }).when(compileProbeService).stageAcceptedRepairs(any(), any(), anyList());
        when(build.isEnabled()).thenReturn(true);
        var workspace = new java.util.concurrent.atomic.AtomicReference<java.nio.file.Path>();
        var buildCount = new java.util.concurrent.atomic.AtomicInteger();
        when(build.executeIn(anyString(), anyString(), isNull())).thenAnswer(call -> {
            var tree = java.nio.file.Path.of(call.getArgument(0, String.class));
            workspace.set(tree);
            assertThat(files.readFile("output/src/Main.java")).isEqualTo("class Main {}");
            boolean initial = buildCount.incrementAndGet() == 1;
            return new BuildOutcome(initial ? BuildResult.COMPILE_ERROR : BuildResult.COMPILE_OK,
                    initial ? "symbol: class Missing" : "", 1, "mvn compile", "cycle-1-probe");
        });
        String repaired = "class Main { String field; }";
        var kind = com.walpro.autobuilder.core.build.BuildErrorClassifier.Kind.CANNOT_FIND_SYMBOL;
        when(injector.inject(anyString(), any())).thenReturn(java.util.Optional.of(
                new com.walpro.autobuilder.core.build.inject.FixProposal(List.of(new FileMutation("src/Main.java", repaired)),
                        new com.walpro.autobuilder.core.build.inject.InjectorFixRecord(
                                "test", kind, "Missing", List.of("src/Main.java"), "repair"))));

        var accepted = new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED,
                GoalProgressState.PROGRESSING, "accepted", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(accepted, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(accepted), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(accepted), anyList()))
                .thenReturn(new NegotiationResult(accepted, List.of(), List.of()));
        var interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(true);
        when(interpretation.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(eq(accepted), anyDouble(), anyBoolean())).thenReturn(interpretation);

        var result = agent.execute(context);

        assertThat(buildCount.get()).isEqualTo(2);
        assertThat(result.hasWindow("merge")).isTrue();
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.outputPath()).isEqualTo("output");
        assertThat(result.candidateTestSuite()).isNull();
        assertThat(files.readFile("output/src/Main.java")).isEqualTo("class Main {}");
        assertThat(files.readFile("mutations/cycle-1/src/Main.java")).isEqualTo(repaired);
        assertThat(workspace.get()).doesNotExist();
    }

    @Test
    void execute_writesRejectedMutationState_andDoesNotEmitRoleMerge() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-123")
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.4, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "no", null);
        EvaluationOutcome negotiated = new EvaluationOutcome(
                0.4, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "final", null);

        when(evaluationHost.evaluate(any(CycleContextData.class))).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(negotiated, List.of(), List.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.success()).thenReturn(false);
        when(interpretation.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.STAGNATING);
        when(evaluationInterpreter.interpret(eq(negotiated), anyDouble(), anyBoolean())).thenReturn(interpretation);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.goalProgress()).isEqualTo(GoalProgressState.STAGNATING);
        assertThat(result.hasWindow("merge")).isFalse();
    }

    // T1-DI: EvaluationAgent must persist mutationState to meta.json immediately so
    // FileVariantCollector can find ACCEPTED variants within the same cycle (meta-step path).

    @Test
    void execute_whenAcceptedAndEvolutionRanThisCycle_delegatesPersistWithAcceptedState() {
        // persistMutationStateToMeta delegates to MutationSnapshotService.persistMutationState;
        // the real persistence logic is unit-tested in MutationSnapshotServiceTest.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .evolutionRanThisCycle(true)
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);

        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        agent.execute(ctx);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(mutationSnapshotService).persistMutationState(captor.capture(), any());
        assertThat(captor.getValue().mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
    }

    @Test
    void execute_whenRejectedAndEvolutionRanThisCycle_delegatesPersistWithRejectedState() {
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .evolutionRanThisCycle(true)
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.3, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "bad", null);

        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.STAGNATING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        agent.execute(ctx);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(mutationSnapshotService).persistMutationState(captor.capture(), any());
        assertThat(captor.getValue().mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
    }

    @Test
    void execute_alwaysDelegatesPersistRegardlessOfEvolution() {
        // persistMutationStateToMeta is always called; MutationSnapshotService decides internally
        // whether to do anything based on evolutionRanThisCycle / mutationPath.
        EvaluationAgent agent = newAgent(List.of());

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .evolutionRanThisCycle(false)
                .build();

        EvaluationOutcome raw = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);

        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        agent.execute(ctx);

        verify(mutationSnapshotService).persistMutationState(any(), any());
    }

    // T3-BR: criteria-aware fingerprint-repeat handling --------------------------

    @Test
    void execute_T3BR_fingerprintRepeats_criteriaUnbanked_forcesFreshLLMCall() {
        EvaluationAgent agent = newAgent(List.of());

        EvaluationOutcome priorOutcome = new EvaluationOutcome(
                0.7, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "stale", null);

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-same")
                .lastEvaluatedEvolutionFingerprint("fp-same")
                .lastEvaluationOutcome(priorOutcome)
                .evaluatorRepeatRetries(0)
                .build();

        when(goalPlannerService.hasAcceptanceCriteria("sub-1")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("sub-1")).thenReturn(false);

        EvaluationOutcome fresh = new EvaluationOutcome(
                0.82, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "fresh", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(fresh, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(fresh), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(fresh), anyList()))
                .thenReturn(new NegotiationResult(fresh, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        // Fresh LLM call happened (not the reuse path).
        verify(evaluationHost, times(1)).evaluate(any());
        // Retry counter incremented from 0 to 1 — still under cap, no REPLAN.
        assertThat(result.evaluatorRepeatRetries()).isEqualTo(1);
        assertThat(result.hasOpenRequest(com.walpro.autobuilder.core.lifecycle.BasicSignals.REPLAN_REQUESTED)).isFalse();
    }

    @Test
    void execute_T3BR_fingerprintRepeats_allCriteriaBanked_reusesPriorOutcome() {
        EvaluationAgent agent = newAgent(List.of());

        EvaluationOutcome priorOutcome = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "prior", null);

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-same")
                .lastEvaluatedEvolutionFingerprint("fp-same")
                .lastEvaluationOutcome(priorOutcome)
                .evaluatorRepeatRetries(0)
                .build();

        when(goalPlannerService.hasAcceptanceCriteria("sub-1")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("sub-1")).thenReturn(true);

        when(problemDetector.detectAndUpdate(any(), eq(priorOutcome), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(priorOutcome), anyList()))
                .thenReturn(new NegotiationResult(priorOutcome, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        // No fresh LLM call — prior outcome was reused.
        verify(evaluationHost, never()).evaluate(any());
        // Retry counter not incremented when criteria are already all banked.
        assertThat(result.evaluatorRepeatRetries()).isEqualTo(0);
    }

    @Test
    void execute_T3BR_fingerprintRepeats_criteriaUnbanked_atCap_emitsReplanRequested() {
        EvaluationAgent agent = newAgent(List.of());

        EvaluationOutcome priorOutcome = new EvaluationOutcome(
                0.7, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "stale", null);

        int oneBelowCap = com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP - 1;

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-same")
                .lastEvaluatedEvolutionFingerprint("fp-same")
                .lastEvaluationOutcome(priorOutcome)
                .evaluatorRepeatRetries(oneBelowCap)
                .build();

        when(goalPlannerService.hasAcceptanceCriteria("sub-1")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("sub-1")).thenReturn(false);

        EvaluationOutcome fresh = new EvaluationOutcome(
                0.7, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "still partial", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(fresh, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(fresh), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(fresh), anyList()))
                .thenReturn(new NegotiationResult(fresh, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.STAGNATING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.evaluatorRepeatRetries())
                .isEqualTo(com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP);
        assertThat(result.hasOpenRequest(com.walpro.autobuilder.core.lifecycle.BasicSignals.REPLAN_REQUESTED)).isTrue();
    }

    @Test
    void execute_T2CRGate_capFires_emitsEvaluatorRepeatCapFiredBehaviourEvent() {
        // T2-CR observability gate: when T3-BR's evaluator-repeat-cap fires the REPLAN path,
        // a behaviour event must be emitted so live-session analysis can confirm whether the
        // cap path actually fires in production. T2-CR's demote-and-narrow refinement remains
        // parked until this event appears in real runs.
        com.walpro.autobuilder.observability.behaviour.BehaviourLogger behaviourLogger =
                mock(com.walpro.autobuilder.observability.behaviour.BehaviourLogger.class);
        EvaluationAgent agent = newAgent(List.of());
        agent.setBehaviourLogger(behaviourLogger);

        EvaluationOutcome priorOutcome = new EvaluationOutcome(
                0.7, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "stale", null);
        int oneBelowCap = com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP - 1;

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .cycleName("cycle-cap")
                .lastEvolutionFingerprint("fp-X")
                .lastEvaluatedEvolutionFingerprint("fp-X")
                .lastEvaluationOutcome(priorOutcome)
                .evaluatorRepeatRetries(oneBelowCap)
                .build();

        when(goalPlannerService.hasAcceptanceCriteria("sub-1")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("sub-1")).thenReturn(false);
        // Non-BUILD_FIX subgoal — cap-fire path is reachable.
        when(goalPlannerService.getGoalById("sub-1")).thenReturn(null);

        EvaluationOutcome fresh = new EvaluationOutcome(
                0.7, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "partial", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(fresh, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(fresh), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(fresh), anyList()))
                .thenReturn(new NegotiationResult(fresh, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.STAGNATING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        agent.execute(ctx);

        verify(behaviourLogger).evaluatorRepeatCapFired(
                eq("cycle-cap"),
                eq("sub-1"),
                eq(com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP),
                eq(com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP),
                eq("fp-X"),
                anyInt(),
                anyInt()
        );
    }

    @Test
    void evaluate_T3BR_buildFixSubgoal_atRetryCap_doesNotEmitReplanRequested() {
        // T1-DN carve-out: at the retry cap, a BUILD_FIX subgoal must NOT emit REPLAN_REQUESTED —
        // replanning would inject new subgoals that also can't pass evaluation while the build is red.
        EvaluationAgent agent = newAgent(List.of());

        EvaluationOutcome priorOutcome = new EvaluationOutcome(
                0.25, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "build broken", null);

        int oneBelowCap = com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP - 1;

        CycleContextData ctx = baseContext().toBuilder()
                .currentGoalId("goal-bf")
                .currentSubGoalId("bf-sub")
                .lastEvolutionFingerprint("fp-same")
                .lastEvaluatedEvolutionFingerprint("fp-same")
                .lastEvaluationOutcome(priorOutcome)
                .evaluatorRepeatRetries(oneBelowCap)
                .build();

        when(goalPlannerService.hasAcceptanceCriteria("bf-sub")).thenReturn(true);
        when(goalPlannerService.allCriteriaDefinedAndBanked("bf-sub")).thenReturn(false);

        GoalEntity buildFixGoal = new GoalEntity();
        buildFixGoal.setStatus(GoalStatus.ACTIVE);
        java.util.Map<String, Object> meta = new java.util.HashMap<>();
        meta.put(BlockerTypes.METADATA_KEY, BlockerTypes.BUILD_FIX);
        buildFixGoal.setMetadata(meta);
        when(goalPlannerService.getGoalById("bf-sub")).thenReturn(buildFixGoal);

        EvaluationOutcome fresh = new EvaluationOutcome(
                0.25, MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING, "still broken", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(fresh, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(fresh), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(fresh), anyList()))
                .thenReturn(new NegotiationResult(fresh, List.of(), List.of()));

        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.STAGNATING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData result = agent.execute(ctx);

        assertThat(result.evaluatorRepeatRetries())
                .isEqualTo(com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer.EVALUATOR_REPEAT_RETRY_CAP);
        assertThat(result.hasOpenRequest(com.walpro.autobuilder.core.lifecycle.BasicSignals.REPLAN_REQUESTED))
                .as("T1-DN: BUILD_FIX subgoal at retry cap must NOT emit REPLAN_REQUESTED")
                .isFalse();
    }

    // --- T1-EC ---------------------------------------------------------------

    @Test
    void execute_T1EC_compileProbeFails_returnsRejectedWithoutCallingLLM() {
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(
                        new BuildOutcome(BuildResult.COMPILE_ERROR, "error: incompatible types", 1500L, "mvn compile", "cycle-1-probe"),
                        null));

        // Probe-fail rawOutcome flows through heuristics/interpreter — stub the pipeline.
        EvaluationOutcome probeRejected = new EvaluationOutcome(
                0.0, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED, "Compile probe failed", null);
        when(problemDetector.detectAndUpdate(any(), any(), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), any(), anyList()))
                .thenReturn(new NegotiationResult(probeRejected, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.NOT_EVALUATED);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        EvaluationAgent agent = newAgent(List.of());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/Main.java", "bad"), Set.of()))
                .previousOutput(Map.of())
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/Main.java", "class Main {}")),
                        List.of(), "summary", "raw"))
                .currentSubGoalId("sg-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        verify(evaluationHost, never()).evaluate(any());
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(result.criteriaAssessments()).isNotNull();
    }

    /**
     * T5-BU: the T4-BE deferral ledger is deleted, so a mutation blocked only by a member a later
     * merge could declare -- the shape that motivated T4-BE (run 2026-05-23, Loan.setReturned) --
     * is rejected like any other compile failure. What must survive is the feedback: the probe
     * outcome stays on the context and the next evolution prompt still names the missing member.
     */
    @Test
    void execute_T5BU_compileBlockedMutation_isRejected_andTheMissingMemberReachesTheNextEvolutionPrompt() {
        String stderr = String.join("\n",
                "[ERROR] /src/main/java/org/sample/LoanService.java:[14,13] cannot find symbol",
                "[ERROR]   symbol:   method setReturned(boolean)",
                "[ERROR]   location: variable loan of type org.sample.Loan");
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(
                        new BuildOutcome(BuildResult.COMPILE_ERROR, stderr, 1500L, "mvn compile", "cycle-1-probe"),
                        null));
        EvaluationOutcome probeRejected = new EvaluationOutcome(
                0.0, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED, "Compile probe failed", null);
        when(problemDetector.detectAndUpdate(any(), any(), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), any(), anyList()))
                .thenReturn(new NegotiationResult(probeRejected, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.NOT_EVALUATED);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        Map<String, String> previous = Map.of(
                "src/main/java/org/sample/Loan.java",
                "package org.sample;\npublic class Loan { private boolean returned; }\n");
        EvaluationAgent agent = newAgent(List.of());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/main/java/org/sample/LoanService.java", "x"), Set.of()))
                .previousOutput(previous)
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/main/java/org/sample/LoanService.java",
                                "package org.sample;\nclass LoanService { void close(Loan loan) { loan.setReturned(true); } }\n")),
                        List.of(), "summary", "raw"))
                .currentSubGoalId("sg-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        verify(evaluationHost, never()).evaluate(any());
        assertThat(result.lastProbeOutcome()).isNotNull();
        assertThat(result.lastProbeOutcome().stderrTail()).contains("setReturned(boolean)");
        String block = com.walpro.autobuilder.protocol.evolution.MissingMemberPromptBlock.render(result);
        assertThat(block).as("the next evolution prompt names the missing member").isNotNull()
                .contains("setReturned").contains("Loan.java");
    }

    // --- T1-FI: steered test-only probe failure (files kept on disk) ----------

    private CompileProbeService.ProbeResult steeredProbeResult(com.walpro.autobuilder.core.merge.MergeRollbackPoint rollbackPoint) {
        // The T4-BN-2 steer path: COMPILE_ERROR confined to test sources on a mixed mutation —
        // probe keeps the files on disk and returns the rollback point (filesOnDisk() == true).
        return new CompileProbeService.ProbeResult(
                new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "src/test/java/MainTest.java:[5,9] error: cannot find symbol", 1500L,
                        "mvn test-compile", "cycle-1-probe"),
                rollbackPoint);
    }

    private CycleContextData mixedMutationContext() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/main/java/Main.java", "changed"), Set.of()))
                .previousOutput(Map.of())
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/main/java/Main.java", "class Main {}"),
                                new FileMutation("src/test/java/MainTest.java", "class MainTest { broken }")),
                        List.of(), "summary", "raw"))
                .currentSubGoalId("sg-1")
                .outputPath("output")
                .build();
    }

    @Test
    void execute_T1FI_steeredTestOnlyProbeFailure_proceedsToLLMEvaluationInsteadOfGateRejection() {
        var rollbackPoint = new com.walpro.autobuilder.core.merge.MergeRollbackPoint(
                "cycle-1-probe", Map.of("src/main/java/Main.java", "", "src/test/java/MainTest.java", ""),
                Set.of("src/main/java/Main.java", "src/test/java/MainTest.java"));
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(steeredProbeResult(rollbackPoint));

        EvaluationOutcome accepted = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "solid main work", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(accepted, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(accepted), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(accepted), anyList()))
                .thenReturn(new NegotiationResult(accepted, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        EvaluationAgent agent = newAgent(List.of());
        CycleContextData result = agent.execute(mixedMutationContext());

        // The steer path must reach the LLM — the gate short-circuit would leave the staged
        // files live in output/ while reporting REJECTED (the run-21 silent-persistence state).
        verify(evaluationHost).evaluate(any());
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        // Accepted → the mutation proceeds to merge; the stale rollback point must be cleared.
        assertThat(result.lastRollbackPoint()).isNull();
    }

    @Test
    void execute_T4BA_fragmentationRejection_recordsPlacementHint() {
        // PackageFragmentationCheck.Conflict order is (simpleName, candidatePath, existingPath):
        // candidatePath is the proposed fragmenting write, existingPath is already on disk.
        var conflict = new com.walpro.autobuilder.core.build.PackageFragmentationCheck.Conflict(
                "Member",
                "src/main/java/com/example/demo/member/Member.java",
                "src/main/java/com/example/demo/Member.java");
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(
                        new BuildOutcome(BuildResult.FRAGMENTATION_REJECTED,
                                "T4-BH: package fragmentation", 0L, "", "cycle-1-probe"),
                        null, List.of(), conflict));

        EvaluationOutcome rejected = new EvaluationOutcome(
                0.0, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED,
                "Package fragmentation rejected by probe", null);
        when(problemDetector.detectAndUpdate(any(), any(), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), any(), anyList()))
                .thenReturn(new NegotiationResult(rejected, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(false);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.REJECTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.NOT_EVALUATED);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        EvaluationAgent agent = newAgent(List.of());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null,
                        Map.of("src/main/java/com/example/demo/member/Member.java", "x"), Set.of()))
                .previousOutput(Map.of())
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/main/java/com/example/demo/member/Member.java", "class Member {}")),
                        List.of(), "summary", "raw"))
                .currentSubGoalId("sg-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        // No LLM call on a fragmentation rejection.
        verify(evaluationHost, never()).evaluate(any());
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        // The relocation conflict is recorded + flagged so ContextLineageTracker carries it to
        // the next cycle's planner/evolution prompt.
        assertThat(result.packageFragmentationThisCycle()).isTrue();
        assertThat(result.packageFragmentation()).isNotNull();
        assertThat(result.packageFragmentation().conflicts()).singleElement()
                .satisfies(c -> {
                    assertThat(c.typeName()).isEqualTo("Member");
                    assertThat(c.existingPath()).isEqualTo("src/main/java/com/example/demo/Member.java");
                    assertThat(c.attemptedPath()).isEqualTo("src/main/java/com/example/demo/member/Member.java");
                });
    }

    @Test
    void execute_T1EC_compileProbeSkipped_proceedsToLLM() {
        // SKIPPED (build disabled) must not block the LLM call
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("disabled"), null));

        EvaluationOutcome llmOutcome = new EvaluationOutcome(
                0.80, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "looks good", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(llmOutcome, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(llmOutcome), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(llmOutcome), anyList()))
                .thenReturn(new NegotiationResult(llmOutcome, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), any(), anyBoolean())).thenReturn(interp);

        EvaluationAgent agent = newAgent(List.of());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/Main.java", "ok"), Set.of()))
                .previousOutput(Map.of())
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/Main.java", "class Main {}")),
                        List.of(), "summary", "raw"))
                .currentSubGoalId("sg-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        verify(evaluationHost).evaluate(any());
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
    }

    @Test
    void persistMutationStateToMeta_delegatesToService_cycle2Scenario() {
        // T1-ED: EvaluationAgent delegates to MutationSnapshotService.persistMutationState.
        // The fallback-create behavior (meta.json missing) is tested in MutationSnapshotServiceTest.
        EvaluationAgent agent = newAgent(List.of());

        EvaluationOutcome raw = new EvaluationOutcome(
                0.86, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(raw, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(raw), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(raw), anyList()))
                .thenReturn(new NegotiationResult(raw, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-2")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/BookController.java", "class BookController {}"), Set.of()))
                .previousOutput(Map.of())
                .currentSubGoalId("goal-ce1310f7")
                .evolutionRanThisCycle(true)
                .build();

        CycleContextData result = agent.execute(ctx);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(mutationSnapshotService).persistMutationState(captor.capture(), any());
        assertThat(captor.getValue().mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
    }

    @Test
    void execute_acceptedOutcome_clearsLastRollbackPointToPreventStaleLeak() {
        // After ACCEPTED, the probe rollback point is no longer the right "undo" target —
        // MergeAgent will commit next. Leaving it set leaks the snapshot into the next cycle,
        // where it could fire against unrelated files (the bug we just fixed).
        com.walpro.autobuilder.core.merge.MergeRollbackPoint probePoint =
                new com.walpro.autobuilder.core.merge.MergeRollbackPoint(
                        "cycle-2-probe", Map.of("src/Main.java", "original"), Set.of());
        when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(
                        new BuildOutcome(BuildResult.COMPILE_OK, "", 100L, "mvn compile", "cycle-2-probe"),
                        probePoint));

        EvaluationOutcome accepted = new EvaluationOutcome(
                0.85, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "ok", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(accepted, List.of()));
        when(problemDetector.detectAndUpdate(any(), eq(accepted), any())).thenReturn(ProblemContext.empty());
        when(heuristicNegotiator.negotiate(any(), eq(accepted), anyList()))
                .thenReturn(new NegotiationResult(accepted, List.of(), List.of()));
        InterpretationResult interp = mock(InterpretationResult.class);
        when(interp.success()).thenReturn(true);
        when(interp.mutationState()).thenReturn(MutationAcceptanceState.ACCEPTED);
        when(interp.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);
        when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean())).thenReturn(interp);

        EvaluationAgent agent = newAgent(List.of());
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-2")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/Main.java", "class Main {}"), Set.of()))
                .previousOutput(Map.of())
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation("src/Main.java", "class Main {}")),
                        List.of(), "s", "r"))
                .currentSubGoalId("sg-1")
                .build();

        CycleContextData result = agent.execute(ctx);

        assertThat(result.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(result.lastRollbackPoint())
                .as("ACCEPTED must clear lastRollbackPoint so it cannot leak into the next REJECTED cycle")
                .isNull();
    }

}
