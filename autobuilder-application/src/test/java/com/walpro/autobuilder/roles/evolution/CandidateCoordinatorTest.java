package com.walpro.autobuilder.roles.evolution;

import com.walpro.autobuilder.agent.evaluation.EvaluationInterpreter;
import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.SignalType;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import com.walpro.autobuilder.model.GoalProgressState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.evaluation.InterpretationResult;
import com.walpro.autobuilder.agent.evolution.EvolutionScript;
/**
 * High-level behavior tests for CandidateCoordinator (pipeline + signals),
 * complementary to CandidateCoordinatorDiffPathTest and CandidateCoordinatorFingerprintTest.
 */
@ExtendWith(MockitoExtension.class)
class CandidateCoordinatorTest {

    private final EvolutionScript script = new EvolutionScript();

    @Mock
    private MutationApplier mutationApplier;

    @Mock
    private FingerprintService fingerprintService;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private ProjectDiffService projectDiffService;
    @Mock private EvolutionGraphService evolutionGraphService;
    @Mock private EvaluationGraphFacade evaluationGraphFacade;
    @Mock private GoalFixture goalPlannerService;

    @Mock
    private ProjectDiffResult diffResult;

    private CandidateCoordinator newAgent() {
        return new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph,
                mutationApplier,
                fingerprintService,
                projectDiffService,
                evolutionGraphService,
                evaluationGraphFacade,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService),
                new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath()
        );
    }

    private CycleContextData baseContext() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .previousAcceptedCycleName(null)
                .outputPath("build/out")
                .previousOutput(Map.of())
                .projectDiff(new ProjectDiffResult(null, Map.of(), Set.of()))
                .build();
    }

    /**
     * Basic evolve() pipeline:
     *  - calls evolutionAgent.evolve(...)
     *  - writes evolutionOutcome and lastEvolutionOutcome
     *  - sets EVOLUTION_OCCURRED when there are changes
     *  - computes and stores projectDiff
     */
    @Test
    void evolve_withChanges_setsEvolutionOccurredAndStoresOutcomeAndDiff() throws Exception {
        CandidateCoordinator agent = newAgent();

        CycleContextData ctx = baseContext();

        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(new FileMutation("src/Main.java", "class Main {}")),
                List.of(),
                "changed 1 file",
                "#raw"
        );

        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any()))
                .thenReturn("fp-1");

        Path outPath = Path.of("build/out");
        when(mutationApplier.resolveOutputPath()).thenReturn(outPath);
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));

        when(projectDiffService.computeDiff(isNull(), eq(outPath), any())).thenReturn(diffResult);

        CycleContextData result = agent.carryOut(ctx);

        // evolution agent was called
        assertThat(script.times(false)).isEqualTo(1);

        // outcome is attached
        assertThat(result.evolutionOutcome()).isEqualTo(outcome);
        assertThat(result.lastEvolutionOutcome()).isEqualTo(outcome);

        // EVOLUTION_OCCURRED signal present because there are changes
        assertThat(DerivedFacts.evolutionOccurred(result)).isTrue();

        // diff computed and stored
        verify(projectDiffService).computeDiff(isNull(), eq(outPath), eq(java.util.Set.of()));
        assertThat(result.projectDiff()).isEqualTo(diffResult);
    }

    /** The built-in's answer is recorded in the graph against the cycle it was asked in; an unusable one is not. */
    @Test
    void anAnswerIsRecordedInTheGraph_anUnusableOneIsNot() throws Exception {
        CandidateCoordinator agent = newAgent();
        CycleContextData ctx = baseContext();
        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(new FileMutation("src/Main.java", "class Main {}")), List.of(), "changed 1 file", "#raw");
        script.answers(outcome);
        lenient().when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");
        lenient().when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));

        agent.carryOut(ctx);

        var asked = org.mockito.ArgumentCaptor.forClass(CycleContextData.class);
        verify(script.registrar).registerEvolution(eq("StaticEvolutionAgent"), asked.capture(), eq(outcome));
        verify(script.graph).recordEvolution(asked.getValue(), outcome);
        assertThat(asked.getValue().cycleName()).isEqualTo("cycle-1");

        org.mockito.Mockito.clearInvocations(script.registrar, script.graph);
        script.answers(new EvolutionOutcome(List.of(), List.of(), EvolutionOutcome.INVALID_PREFIX + "no fence", "raw text"));
        CycleContextData unusable = agent.carryOut(ctx);

        assertThat(unusable.evolutionOutcome().summary()).isEqualTo("Invalid response: no fence");
        assertThat(unusable.evolutionOutcome().rawResponse()).isEqualTo("raw text");
        org.mockito.Mockito.verifyNoInteractions(script.registrar, script.graph);
    }

    @Test
    void evolve_withoutChanges_doesNotSetEvolutionOccurredSignal() throws Exception {
        CandidateCoordinator agent = newAgent();

        CycleContextData ctx = baseContext();

        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(),       // no added/changed files
                List.of(),       // no deletions
                "no-op",
                "#raw"
        );

        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any()))
                .thenReturn("fp-1");

        Path outPath = Path.of("build/out");
        when(mutationApplier.resolveOutputPath()).thenReturn(outPath);
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));
        when(projectDiffService.computeDiff(isNull(), eq(outPath), any())).thenReturn(diffResult);

        CycleContextData result = agent.carryOut(ctx);

        assertThat(DerivedFacts.evolutionOccurred(result)).isFalse();
    }

    @Test
    void execute_afterStagnationInsight_usesDivergentEvolutionOnce() throws Exception {
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(
                            List.of(new FileMutation("src/Main.java", "class Main {}")),
                            List.of(),
                            "normal",
                            "#normal"
                    ));

        script.answersDivergent(new EvolutionOutcome(
                            List.of(new FileMutation("src/Main.java", "class Main { /* divergent */ }")),
                            List.of(),
                            "divergent",
                            "#divergent"
                    ));

        when(fingerprintService.computeEvolutionFingerprint(any()))
                .thenReturn("fp-1");
        when(mutationApplier.resolveOutputPath())
                .thenReturn(Path.of("build/out"));
        when(projectDiffService.computeDiff(any(), any(), any()))
                .thenReturn(new ProjectDiffResult(null, Map.of(), Set.of()));

        CycleContextData context = baseContext()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"));

        // simulate stagnation
        context = context.issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.STAGNATION, 1.0, "stagnating", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.1)));

        // first execute() → divergent
        CycleContextData first = agent.carryOut(context);
        assertThat(first.evolutionOutcome().rawResponse()).isEqualTo("#divergent");
        assertThat(script.times(true)).isEqualTo(1);
        assertThat(script.times(false)).isZero();

        // second execute() → normal again (flag consumed)
        CycleContextData second = agent.carryOut(first);
        assertThat(second.evolutionOutcome().rawResponse()).isEqualTo("#normal");
        assertThat(script.times(true)).isEqualTo(1);
        assertThat(script.times(false)).isPositive();
    }

    @Test
    void execute_usesDivergentWhenEvaluationInterpretationIsRegressing() throws Exception {
        CandidateCoordinator agent = newAgent();

        script.answersDivergent(new EvolutionOutcome(
                            List.of(new FileMutation("src/Main.java", "class Main { /* divergent */ }")),
                            List.of(),
                            "divergent",
                            "#divergent"
                    ));

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        when(projectDiffService.computeDiff(any(), any(), any()))
                .thenReturn(new ProjectDiffResult(null, Map.of(), Set.of()));

        // mock interpretation -> REGRESSING
        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.REGRESSING);

        CycleContextData context = baseContext()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"))
                .withEvaluationInterpretation(interpretation);

        CycleContextData result = agent.carryOut(context);

        assertThat(result.evolutionOutcome().rawResponse()).isEqualTo("#divergent");
        assertThat(script.times(true)).isEqualTo(1);
        assertThat(script.times(false)).isZero();
    }

    @Test
    void execute_usesNormalEvolutionWhenInterpretationIsNotRegressing() throws Exception {
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(
                            List.of(new FileMutation("src/Main.java", "class Main {}")),
                            List.of(),
                            "normal",
                            "#normal"
                    ));

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        when(projectDiffService.computeDiff(any(), any(), any()))
                .thenReturn(new ProjectDiffResult(null, Map.of(), Set.of()));

        InterpretationResult interpretation = mock(InterpretationResult.class);
        when(interpretation.goalProgress()).thenReturn(GoalProgressState.PROGRESSING);

        CycleContextData context = baseContext()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"))
                .withEvaluationInterpretation(interpretation);

        CycleContextData result = agent.carryOut(context);

        assertThat(result.evolutionOutcome().rawResponse()).isEqualTo("#normal");
        assertThat(script.times(false)).isEqualTo(1);
        assertThat(script.times(true)).isZero();
    }

    // ── T2-CC: #NoDiff server-side surface-scan guard ────────────────────────

    @Test
    void noDiff_withNoGraphEvaluation_emitsEvolutionNoopDirectly() throws Exception {
        // LLM says #NoDiff and the graph has NO prior evaluation for this subgoal.
        // Cross-subgoal deferred-merge case: previousOutput contains code from a prior subgoal's
        // merge that already covers this feature — observation exists, so we trust the LLM and emit
        // EVOLUTION_NOOP immediately (single-cycle promotion).
        // T1-CS: the null-eval noOp path now requires output observation before trusting #NoDiff.
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — implementation appears complete", "#NoDiff", false, true));
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sub-1")).thenReturn(null);

        // Provide output observation for the subgoal — simulates deferred-merge case
        CycleContextData ctx = baseContext()
                .withCurrentSubGoalId("sub-1")
                .withCurrentSubGoalDescription("GET /books endpoint")
                .withPreviousOutput(Map.of("BookController.java", "public class BookController { @GetMapping(\"/books\") public List<Book> getBooks() {} }"));

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("deferred-merge #NoDiff with output observation must emit EVOLUTION_NOOP directly")
                .isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isFalse();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
    }

    @Test
    void noDiff_T1CS_withNoGraphEvaluation_andNoOutputObservation_injectsDivergenceRequest() throws Exception {
        // T1-CS: LLM says #NoDiff, graph has NO prior evaluation, but previousOutput is empty
        // (brand-new subgoal, code was never written). Must NOT emit EVOLUTION_NOOP — instead
        // emit DIVERGENCE_REQUEST so the next cycle runs a real divergent evolution.
        CandidateCoordinator agent = newAgent();

        EvolutionOutcome noDiffOutcome = new EvolutionOutcome(List.of(), List.of(), "#NoDiff — implementation appears complete", "#NoDiff", false, true);

        script.answers(noDiffOutcome);
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sub-1")).thenReturn(null);

        // No output observation — empty previousOutput simulates a fresh subgoal
        CycleContextData ctx = baseContext()
                .withCurrentSubGoalId("sub-1")
                .withCurrentSubGoalDescription("POST /members endpoint with name and email validation");

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("T1-CS: #NoDiff with no output observation must NOT emit EVOLUTION_NOOP")
                .isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST))
                .as("T1-CS: must inject DIVERGENCE_REQUEST so next cycle runs real evolution")
                .isTrue();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
        assertThat(script.times(true)).isZero();
    }

    @Test
    void noDiff_withRejectedGraphEvaluation_rejectsUnverifiedNoDiffAndForcesDivergence() throws Exception {
        // LLM says #NoDiff but the graph shows last evaluation was REJECTED → unverified.
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — implementation appears complete", "#NoDiff", false, true));
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sub-1")).thenReturn("REJECTED");

        CycleContextData ctx = baseContext().withCurrentSubGoalId("sub-1");

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP)).isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isTrue();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
    }

    @Test
    void noDiff_withAcceptedGraphEvaluation_emitsEvolutionNoop() throws Exception {
        // LLM says #NoDiff and the graph confirms last evaluation was ACCEPTED → trust it.
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — implementation appears complete", "#NoDiff", false, true));
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sub-1")).thenReturn("ACCEPTED");

        CycleContextData ctx = baseContext().withCurrentSubGoalId("sub-1");

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("#NoDiff confirmed by graph must emit EVOLUTION_NOOP")
                .isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isFalse();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
    }

    @Test
    void noDiff_T1DO_stopWordOnlyDescription_hasNoObservation_doesNotEmitNoOp() throws Exception {
        // T1-DO fail-closed: the description consists entirely of stop-words and short tokens so
        // extractSurfaceScanTerms returns an empty set. The old fail-open path would return true
        // (conservatively trust #NoDiff) even though no observation exists. After T1-DO the empty
        // set is treated as "no anchor — refuse" and DIVERGENCE_REQUEST is emitted instead.
        CandidateCoordinator agent = newAgent();

        EvolutionOutcome noDiffOutcome = new EvolutionOutcome(
                List.of(), List.of(), "#NoDiff — already done", "#NoDiff", false, true);
        script.answers(noDiffOutcome);
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sg-generic")).thenReturn(null);

        // Description: all stop-words — extractSurfaceScanTerms yields empty terms.
        // previousOutput: a Spring Boot controller that contains common English words (e.g. "status",
        // "request") — the old ≥4-char tokeniser would have matched these against the description.
        CycleContextData ctx = baseContext()
                .withCurrentSubGoalId("sg-generic")
                .withCurrentSubGoalDescription("When the request returns a valid status")
                .withPreviousOutput(Map.of(
                        "OrderController.java",
                        "public class OrderController { public ResponseEntity<Order> getOrder(@RequestParam String status) { return ResponseEntity.ok(null); } }"));

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("T1-DO: stop-word-only description must NOT emit EVOLUTION_NOOP")
                .isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST))
                .as("T1-DO: empty anchor set must emit DIVERGENCE_REQUEST")
                .isTrue();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
    }

    @Test
    void noDiff_T1DO_featureNamedSubgoal_findsObservation_emitsNoOp() throws Exception {
        // T1-DO regression: a feature-named subgoal with an HTTP path in the description
        // produces a non-empty anchor set and finds a matching observation in previousOutput —
        // EVOLUTION_NOOP must still be emitted (deferred-merge trust preserved).
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — endpoint exists", "#NoDiff", false, true));
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sg-books")).thenReturn(null);

        CycleContextData ctx = baseContext()
                .withCurrentSubGoalId("sg-books")
                .withCurrentSubGoalDescription("Implement POST /books endpoint")
                .withPreviousOutput(Map.of(
                        "BookController.java",
                        "public class BookController { @PostMapping(\"/books\") public Book create(@RequestBody Book b) { return b; } }"));

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("T1-DO: feature subgoal with a matching observation must emit EVOLUTION_NOOP")
                .isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isFalse();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
    }

    @Test
    void noDiff_onActiveBuildFixSubgoal_T1DN_forcesDivergence_andDoesNotEmitEvolutionNoOp() throws Exception {
        // T1-DN inner gate: LLM says #NoDiff on a BUILD_FIX subgoal (freshly injected, lastEvalStatus=null).
        // The build being broken is a concrete observation — must force divergence regardless of graph state.
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — build already fixed", "#NoDiff", false, true));
        // No graph stub needed — the BUILD_FIX gate fires before the graph facade is ever consulted.

        GoalEntity buildFixGoal = new GoalEntity();
        buildFixGoal.setStatus(GoalStatus.ACTIVE);
        java.util.Map<String, Object> meta = new java.util.HashMap<>();
        meta.put(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE, BlockerTypes.BUILD_FIX);
        buildFixGoal.setMetadata(meta);
        when(goalPlannerService.getGoalById("bf-1")).thenReturn(buildFixGoal);

        CycleContextData ctx = baseContext()
                .withCurrentSubGoalId("bf-1")
                .withCurrentSubGoalDescription("Fix compile error: no POM in this directory");

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP))
                .as("T1-DN: BUILD_FIX #NoDiff must NOT emit EVOLUTION_NOOP")
                .isFalse();
        assertThat(result.answerRefused()).as("T1-IE: the refusal is recorded for the stuck layer")
                .isEqualTo("a build-fix goal: only a change can complete it");
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST))
                .as("T1-DN: must inject DIVERGENCE_REQUEST")
                .isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED))
                .as("T1-DN: must also set REPETITION_DETECTED")
                .isTrue();
        assertThat(result.evolutionRanThisCycle()).as("T2-DH: #NoDiff must not set evolutionRanThisCycle").isFalse();
        // Graph lookup must NOT have been called — inner gate fires before it.
        verify(evaluationGraphFacade, never()).findLatestEvaluationStatusForSubgoal(any());
    }

    // ── T2-AO: DIVERGENCE_REQUEST lifecycle ──────────────────────────────────

    @Test
    void divergenceRequest_consumed_when_fingerprintChanges() throws Exception {
        CandidateCoordinator agent = newAgent();

        // LLM produces a new fingerprint → divergence happened → signal should be consumed
        script.answersDivergent(new EvolutionOutcome(
                            List.of(new FileMutation("src/A.java", "new content")), List.of(), "diverged", "#raw"));
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-new");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        doNothing().when(mutationApplier).applyRegularMutations(any());
        when(projectDiffService.computeDiff(any(), any(), any()))
                .thenReturn(new ProjectDiffResult(null, Map.of(), Set.of()));

        CycleContextData ctx = baseContext()
                .withLastEvolutionFingerprint("fp-old")  // different from fp-new → actually diverged
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.10)));

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST))
                .as("DIVERGENCE_REQUEST should be consumed after actual divergence")
                .isFalse();
    }

    @Test
    void divergenceRequest_retained_when_fingerprintUnchanged() throws Exception {
        CandidateCoordinator agent = newAgent();

        // LLM produces the same fingerprint → no real divergence → signal should be kept alive
        script.answersDivergent(new EvolutionOutcome(
                            List.of(new FileMutation("src/A.java", "same content")), List.of(), "no change", "#raw"));
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-same");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        doNothing().when(mutationApplier).applyRegularMutations(any());
        when(projectDiffService.computeDiff(any(), any(), any()))
                .thenReturn(new ProjectDiffResult(null, Map.of(), Set.of()));

        CycleContextData ctx = baseContext()
                .withLastEvolutionFingerprint("fp-same")  // same as produced → no divergence
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.10)));

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST))
                .as("DIVERGENCE_REQUEST should be kept when LLM did not actually diverge")
                .isTrue();
    }

    // ── T1-EF: ROLE_EVALUATION emitted when evolution writes files ──────────

    @Test
    void evolve_withChanges_emitsRoleEvaluationSignal() throws Exception {
        // T1-EF: after a compile-probe rejection, ROLE_EVALUATION decays below the eligibility
        // threshold. Meta-step-only evolution cycles must re-emit ROLE_EVALUATION whenever they
        // write files so evaluation is eligible again on the next signal-driven phase.
        CandidateCoordinator agent = newAgent();

        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(new FileMutation("src/Main.java", "class Main {}")),
                List.of(),
                "changed 1 file",
                "#raw"
        );

        script.answers(outcome);
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));
        when(projectDiffService.computeDiff(any(), any(), any())).thenReturn(diffResult);

        CycleContextData result = agent.carryOut(baseContext());

        assertThat(result.hasWindow("evaluation"))
                .as("T1-EF: writing files must reinstate evaluation participation so it is eligible")
                .isTrue();
        assertThat(result.windowBoost("evaluation"))
                .as("T1-EF: evaluation participation must clear the 0.10 eligibility threshold")
                .isGreaterThanOrEqualTo(0.10);
    }

    @Test
    void evolve_withoutChanges_doesNotEmitRoleEvaluationSignal() throws Exception {
        // Symmetric to evolve_withoutChanges_doesNotSetEvolutionOccurredSignal — when nothing is
        // written, ROLE_EVALUATION is not reinstated. Prevents accidental over-emission.
        CandidateCoordinator agent = newAgent();

        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(), List.of(), "no-op", "#raw");

        script.answers(outcome);
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));
        when(projectDiffService.computeDiff(any(), any(), any())).thenReturn(diffResult);

        CycleContextData result = agent.carryOut(baseContext());

        assertThat(result.hasWindow("evaluation"))
                .as("T1-EF: noOp evolution must not reinstate ROLE_EVALUATION")
                .isFalse();
    }

    // ── T1-EE: EVOLUTION_NOOP signal carries subGoalId in meta ──────────────

    @Test
    void noDiff_emittedNoOpSignal_carriesSubGoalIdInMeta() throws Exception {
        // T1-EE: EVOLUTION_NOOP signal must carry the originating subGoalId so CycleCoordinator
        // can reject a stale signal if evaluation has advanced the pointer mid-cycle.
        CandidateCoordinator agent = newAgent();

        script.answers(new EvolutionOutcome(List.of(), List.of(), "#NoDiff — already present", "#NoDiff", false, true));
        when(evaluationGraphFacade.findLatestEvaluationStatusForSubgoal("sg-test")).thenReturn("ACCEPTED");

        CycleContextData ctx = baseContext().withCurrentSubGoalId("sg-test");

        CycleContextData result = agent.carryOut(ctx);

        assertThat(result.hasOpenRequest(BasicSignals.EVOLUTION_NOOP)).isTrue();
        com.walpro.autobuilder.run.ChannelRequest noOpSignal =
                result.peekRequest(BasicSignals.EVOLUTION_NOOP);
        assertThat(noOpSignal.meta()).isNotNull();
        assertThat(noOpSignal.meta().get("subGoalId"))
                .as("T1-EE: EVOLUTION_NOOP must carry originating subGoalId")
                .isEqualTo("sg-test");
    }

}
