package com.walpro.autobuilder.roles.evaluation;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.agent.evaluation.score.ScoringService;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.heuristic.EvaluationHeuristic;
import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.run.analysis.HeuristicOpinion;
import com.walpro.autobuilder.run.analysis.NegotiationResult;
import com.walpro.autobuilder.run.analysis.ProblemContext;
import com.walpro.autobuilder.analysis.problem.ProblemDetector;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.build.CompileProbeService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MutationSnapshotService;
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
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.evaluation.InterpretationResult;
import com.walpro.autobuilder.agent.evaluation.EvaluationHost;
import com.walpro.autobuilder.agent.evaluation.ParsedEvaluation;
import com.walpro.autobuilder.agent.evaluation.EvaluationInterpreter;
/**
 * T2-ES: when re-asking has demonstrably stopped working, change the question.
 *
 * <p>The shape under test is run {@code 2026-09-13_09-44-03}'s: one heuristic rejecting seven
 * consecutive mutations for one parallel store, while the only thing that changed between the
 * second attempt and the seventh was the integer in the warning text. Driven through
 * {@code execute()} rather than by calling the streak update directly, because the carry-forward
 * of the streak map across cycles is half of what makes a repeat countable.
 */
@ExtendWith(MockitoExtension.class)
class EvaluationCoordinatorStructuralEscalationTest {

    @Mock private EvaluationHost evaluationHost;
    @Mock(answer = org.mockito.Answers.RETURNS_DEEP_STUBS) private ScoringService scoringService;
    @Mock private EvaluationInterpreter evaluationInterpreter;
    @Mock private ProblemDetector problemDetector;
    @Mock private HeuristicNegotiator heuristicNegotiator;
    @Mock private EvaluationGraphFacade graphFacade;
    @Mock private EvaluationActionRegistrar evaluationActionRegistrar;
    @Mock private GoalFixture goalPlannerService;
    @Mock private MutationSnapshotService mutationSnapshotService;
    @Mock private CompileProbeService compileProbeService;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path probeRoot;
    @Mock private BlockerSubgoalInjector blockerSubgoalInjector;

    private EvaluationCoordinator agent;

    /** The two ways out, as StoreCoherenceHeuristic states them. */
    private static final List<String> PATHS = List.of(
            "BookRepository is the only type that declares a collection of 'Book'",
            "BookStore is the only type that declares a collection of 'Book'");

    @BeforeEach
    void setUp() {
        com.walpro.autobuilder.build.ProbeWorkspaces.serveEmpty(compileProbeService, probeRoot);
        lenient().when(compileProbeService.probeInWorkspace(any(), any(), anyBoolean())).thenReturn(
                new CompileProbeService.ProbeResult(BuildOutcome.skipped("disabled in test"), null));

        agent = new EvaluationCoordinator(
                evaluationHost, scoringService, evaluationInterpreter, problemDetector,
                heuristicNegotiator, List.<EvaluationHeuristic>of(), graphFacade,
                evaluationActionRegistrar, com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.requirements(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                compileProbeService, com.walpro.autobuilder.testsupport.JournalStandIns.followsTheProposal());
        agent.setBlockerSubgoalInjector(blockerSubgoalInjector);
        lenient().when(blockerSubgoalInjector.injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt()))
                .thenReturn(BlockerSubgoalInjector.StructuralDefectEscalation.injected("goal-injected"));

        lenient().when(problemDetector.detectAndUpdate(any(), any(), any()))
                .thenReturn(ProblemContext.empty());
        lenient().when(evaluationInterpreter.interpret(any(), anyDouble(), anyBoolean()))
                .thenReturn(new InterpretationResult(
                        0.5, 0.5, 0.0, true, MutationAcceptanceState.REJECTED, false,
                        GoalProgressState.STAGNATING));
    }

    /**
     * Drives one cycle whose negotiation rejects on a CRITICAL structural defect finding, and
     * returns the resulting context so the next cycle can inherit its streak map — which is what
     * {@code ContextLineageTracker} does in production while the subgoal is unchanged.
     */
    private CycleContextData rejectOnce(CycleContextData previous, String subject, String rationale) {
        HeuristicOpinion finding = HeuristicOpinion.ofDefectWithScore(
                "StoreCoherenceHeuristic", 0.9,
                MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING,
                rationale, 0.4,
                new HeuristicOpinion.StructuralDefect(subject, PATHS));

        EvaluationOutcome rejected = new EvaluationOutcome(0.4, MutationAcceptanceState.REJECTED,
                GoalProgressState.STAGNATING, rationale, null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(rejected, List.of()));
        when(heuristicNegotiator.negotiate(any(), any(), any()))
                .thenReturn(new NegotiationResult(rejected, List.of(finding), List.of(finding)));

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .projectDiff(new ProjectDiffResult(null,
                        Map.of("src/main/java/BookStore.java", rationale), Set.of()))
                .previousOutput(Map.of("src/main/java/Book.java", "class Book {}"))
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-" + rationale)
                .build();
        if (previous != null) {
            context = context.withCriticalHeuristicStreaks(previous.criticalHeuristicStreaks());
        }
        return agent.carryOut(context);
    }

    /**
     * The threshold spends the first two cycles on the warning surface — no warning on the first
     * firing, the persistent-warning block from the second — so escalating on the third gives
     * re-asking exactly one chance to work.
     */
    @Test
    void escalatesOnTheThirdConsecutiveCycle_notBefore() {
        CycleContextData c1 = rejectOnce(null, "Book", "declared in BookRepository:12, BookStore:14");
        verify(blockerSubgoalInjector, never())
                .injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt());

        CycleContextData c2 = rejectOnce(c1, "Book", "declared in BookRepository:12, BookStore:14");
        verify(blockerSubgoalInjector, never())
                .injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt());

        rejectOnce(c2, "Book", "declared in BookRepository:12, BookStore:11");

        verify(blockerSubgoalInjector, times(1)).injectStructuralDefectRedirection(
                eq("StoreCoherenceHeuristic"), eq("Book"), eq(PATHS), eq(3));
    }

    /**
     * The field shape, and the reason a content fingerprint could not do this job: across those
     * three cycles the rationale is a different string every time, because the model rewrote the
     * file and the declaration moved. The streak counts the subject, so it still reaches three.
     */
    @Test
    void aRationaleThatMovesWithEveryRewrite_stillCountsAsOneDefect() {
        CycleContextData c1 = rejectOnce(null, "Book", "declared in BookRepository:12, BookStore:14");
        CycleContextData c2 = rejectOnce(c1, "Book", "declared in BookRepository:12, BookStore:11");
        CycleContextData c3 = rejectOnce(c2, "Book", "declared in BookRepository:12, BookStore:13");

        assertThat(c3.criticalHeuristicStreaks()).containsEntry("StoreCoherenceHeuristic|Book", 3);
        verify(blockerSubgoalInjector, times(1)).injectStructuralDefectRedirection(
                anyString(), eq("Book"), any(), eq(3));
    }

    /**
     * The other half of keying on the subject: a heuristic that finds something different each
     * cycle is not repeating itself, and escalating there would offer resolution paths for a
     * defect that is no longer the one in the way.
     */
    @Test
    void aChangedSubjectIsNotARepeat_andDoesNotEscalate() {
        CycleContextData c1 = rejectOnce(null, "Book", "declared in BookRepository:12, BookStore:14");
        CycleContextData c2 = rejectOnce(c1, "Member", "declared in MemberRepository:9, MemberStore:7");
        CycleContextData c3 = rejectOnce(c2, "Loan", "declared in LoanRepository:4, LoanStore:6");

        assertThat(c3.criticalHeuristicStreaks()).containsEntry("StoreCoherenceHeuristic|Loan", 1);
        verify(blockerSubgoalInjector, never())
                .injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt());

        // T2-ES CONSEQUENCE, pinned because it narrows a channel this repo relies on: warnings
        // render from a streak of 2, so three findings about three DIFFERENT subjects now render
        // NO persistent warning where name-keying would have rendered one claiming "critical for
        // 3 consecutive cycles". That claim was false -- it was three different defects -- but the
        // block was the channel that carried a diagnosis when the T4-BX relay was dead (T1-GA).
        // Recorded here so the coverage question is visible rather than discovered in a run.
        assertThat(c3.persistentHeuristicWarnings()).isEmpty();
    }

    /**
     * Pre-T2-ES behaviour for findings about the mutation's statistics rather than its structure:
     * no subject, so the key is the heuristic's own name and nothing escalates, because there are
     * no alternatives to offer.
     */
    @Test
    void aFindingWithNoStructuralSubject_keysOnItsNameAndNeverEscalates() {
        HeuristicOpinion plain = HeuristicOpinion.ofDefectWithScore(
                "MergeRegressionHeuristic", 0.9,
                MutationAcceptanceState.REJECTED, GoalProgressState.STAGNATING,
                "score regressed", 0.4);
        assertThat(plain.identityKey()).isEqualTo("MergeRegressionHeuristic");
        assertThat(plain.defect()).isNull();

        EvaluationOutcome rejected = new EvaluationOutcome(0.4, MutationAcceptanceState.REJECTED,
                GoalProgressState.STAGNATING, "score regressed", null);
        when(evaluationHost.evaluate(any())).thenReturn(new ParsedEvaluation(rejected, List.of()));
        when(heuristicNegotiator.negotiate(any(), any(), any()))
                .thenReturn(new NegotiationResult(rejected, List.of(plain), List.of(plain)));

        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-x")
                .projectDiff(new ProjectDiffResult(null, Map.of("src/main/java/A.java", "x"), Set.of()))
                .previousOutput(Map.of())
                .currentGoalId("goal-1")
                .currentSubGoalId("sub-1")
                .lastEvolutionFingerprint("fp-1")
                .build();

        CycleContextData out = agent.carryOut(
                agent.carryOut(agent.carryOut(context).withCriticalHeuristicStreaks(
                        agent.carryOut(context).criticalHeuristicStreaks())));

        assertThat(out.criticalHeuristicStreaks()).containsKey("MergeRegressionHeuristic");
        verify(blockerSubgoalInjector, never())
                .injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt());
    }

    /**
     * The event says what the escalation DID. Its first field firing (2026-09-14) recorded
     * "escalated" while the injector had skipped on an active blocker subgoal at debug level, so
     * the ledger claimed a work item that did not exist.
     */
    @Test
    void theEventCarriesTheInjectorsOutcome_includingASkip() {
        com.walpro.autobuilder.platform.behaviour.BehaviourLogger behaviourLogger =
                org.mockito.Mockito.mock(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        agent.setBehaviourLogger(behaviourLogger);
        when(blockerSubgoalInjector.injectStructuralDefectRedirection(anyString(), anyString(), any(), anyInt()))
                .thenReturn(BlockerSubgoalInjector.StructuralDefectEscalation.skipped("a blocker subgoal is already active"));

        CycleContextData c1 = rejectOnce(null, "Book", "declared in BookRepository:12, BookStore:14");
        CycleContextData c2 = rejectOnce(c1, "Book", "declared in BookRepository:12, BookStore:14");
        rejectOnce(c2, "Book", "declared in BookRepository:12, BookStore:11");

        verify(behaviourLogger).structuralDefectEscalated(anyString(), eq("StoreCoherenceHeuristic"), eq("Book"),
                eq(3), eq(PATHS), org.mockito.ArgumentMatchers.isNull(), eq("skipped: a blocker subgoal is already active"));
    }
}
