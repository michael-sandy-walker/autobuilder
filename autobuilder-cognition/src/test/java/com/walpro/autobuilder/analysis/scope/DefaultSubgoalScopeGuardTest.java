package com.walpro.autobuilder.analysis.scope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.walpro.autobuilder.capability.api.ScopeReviewCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.analysis.GoalReadings;
import com.walpro.autobuilder.graph.scope.ScopeActionRegistrar;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DefaultSubgoalScopeGuardTest {

    @Mock private ScopeReviewCapability reviewer;
    @Mock private GoalReadings goalPlannerService;
    @Mock private ScopeActionRegistrar scopeActionRegistrar;

    private DefaultSubgoalScopeGuard guard;
    private final List<CapabilityRunner.Scope> attempts = new java.util.ArrayList<>();
    private final CapabilityRunner runner = new CapabilityRunner() {
        @Override
        public <I, O> CapabilityResult<O> run(com.walpro.autobuilder.capability.api.Capability<I, O> capability, I request,
                                              Scope scope, java.util.function.Predicate<O> usable) {
            attempts.add(scope);
            return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
        }
    };

    private void answers(ScopeReviewCapability.Answer answer) {
        when(reviewer.execute(any(), any())).thenReturn(new CapabilityResult.Success<>(answer, List.of(), Map.of()));
    }

    @BeforeEach
    void setUp() {
        when(reviewer.descriptor()).thenReturn(new BuiltInScopeReviewer(null, null).descriptor());
        guard = new DefaultSubgoalScopeGuard(reviewer, runner, goalPlannerService, scopeActionRegistrar);
        clearInvocations(reviewer);
    }

    private static CycleContextData baseCtx() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                
                .remainingGoals(List.of())
                .completedGoals(List.of())
                .build();
    }

    private static ProjectDiffResult diffWithChanges() {
        return new ProjectDiffResult(
                null,
                Map.of("src/main/java/X.java", "class X {}"),
                Set.of()
        );
    }

    private static ProjectDiffResult diffNoChanges() {
        return new ProjectDiffResult(
                null,
                Map.of(),
                Set.of()
        );
    }

    @Test
    void guard_returnsNull_whenCtxNull() {
        assertThat(guard.guard(null)).isNull();
        verifyNoInteractions(reviewer, goalPlannerService);
    }

    @Test
    void guard_alwaysClearsScopeSignalsAndBestMatch_perCycle() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("") // triggers early return after clearing
                .withBestMatchSubGoalId("old-best")
                .withScopeGuardResult(com.walpro.autobuilder.run.ScopeGuardResult.MISMATCH)
                .withScopeGuardResult(com.walpro.autobuilder.run.ScopeGuardResult.OUT_OF_SCOPE);

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(out.bestMatchSubGoalId()).isNull();

        verifyNoInteractions(reviewer, goalPlannerService);
    }

    @Test
    void guard_noops_whenNoSubGoalId() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId(null)
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        CycleContextData out = guard.guard(in);

        // It should clear (nothing to clear here) and return; no scope assessment.
        verifyNoInteractions(reviewer, goalPlannerService);
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
        assertThat(out.bestMatchSubGoalId()).isNull();
    }

    @Test
    void guard_noops_whenNoDiff() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(null)
                .withUnmergedEvolutionWork(true);

        CycleContextData out = guard.guard(in);

        verifyNoInteractions(reviewer, goalPlannerService);
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
    }

    @Test
    void guard_noops_whenEvolutionDidNotOccur() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffWithChanges());

        CycleContextData out = guard.guard(in);

        verifyNoInteractions(reviewer, goalPlannerService);
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
    }

    @Test
    void guard_noops_whenDiffHasNoChanges() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffNoChanges())
                .withUnmergedEvolutionWork(true);

        CycleContextData out = guard.guard(in);

        verifyNoInteractions(reviewer, goalPlannerService);
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
    }

    @Test
    void guard_failOpen_whenJudgeThrows() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(reviewer.execute(any(), any())).thenThrow(new RuntimeException("boom"));

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
        assertThat(out.bestMatchSubGoalId()).isNull();

        verify(goalPlannerService).getRemainingGoals();
        verify(reviewer).execute(any(), any());
    }

    @Test
    void guard_setsOutOfScope_andBestMatch_whenHighConfidenceAndUsableBestMatch() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        List<GoalView> remaining = List.of(new GoalEntity("sub-2", "pour ink", "planner", null, null));
        List<GoalView> completed = List.of(new GoalEntity("sub-0", "find ink", "planner", null, null));
        when(goalPlannerService.getRemainingGoals()).thenReturn(remaining);
        when(goalPlannerService.getCompletedGoals()).thenReturn(completed);

        answers(new ScopeReviewCapability.Outside("wrong subgoal", "sub-2"));

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.scopeOutOfScope(out)).isTrue();
        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
        assertThat(out.peekRequest(BasicSignals.REPLAN_REQUESTED)).isNull();
        assertThat(out.bestMatchSubGoalId()).isEqualTo("sub-2");

        ArgumentCaptor<ScopeReviewCapability.Request> asked = ArgumentCaptor.forClass(ScopeReviewCapability.Request.class);
        verify(reviewer).execute(asked.capture(), any());
        assertThat(asked.getValue().goal()).isEqualTo(new ScopeReviewCapability.Goal("sub-1", null));
        assertThat(asked.getValue().open()).containsExactly(new ScopeReviewCapability.Goal("sub-2", "pour ink"));
        assertThat(asked.getValue().closed()).containsExactly(new ScopeReviewCapability.Goal("sub-0", "find ink"));
        assertThat(asked.getValue().change().files()).containsOnlyKeys("src/main/java/X.java");
        assertThat(attempts).singleElement().satisfies(scope -> assertThat(scope.goals()).contains("sub-1"));

        verify(goalPlannerService).getRemainingGoals();
        verify(goalPlannerService).isOpenStructuralRepairLeaf("sub-1"); // T2-EM consult
        verifyNoMoreInteractions(goalPlannerService);
    }

    @Test
    void guard_skipsSuppression_whenLeafIsOpenStructuralRepairTarget() {
        // T2-EM (run 20): the repair leaf spawned to provide POST /loans had its actuator
        // disarmed by the scope-mismatch suppression while the structural guard kept refusing
        // closure on the same absent endpoint — can't close, can't fix. While the leaf's named
        // gap is still open, an out-of-scope opinion must not emit the suppression signals.
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("repair-leaf")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.isOpenStructuralRepairLeaf("repair-leaf")).thenReturn(true);
        answers(new ScopeReviewCapability.Outside("looks off-scope", null));

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isFalse();
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(out.peekRequest(BasicSignals.REPLAN_REQUESTED)).isNull();
        assertThat(out.bestMatchSubGoalId()).isNull();
    }

    @Test
    void guard_stillSuppresses_whenRepairLeafGapAlreadyClosed() {
        // Exemption ends with the gap: once the endpoint is built (or the leaf is not a
        // structural work item at all), the ordinary suppression applies unchanged.
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("repair-leaf")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.isOpenStructuralRepairLeaf("repair-leaf")).thenReturn(false);
        answers(new ScopeReviewCapability.Outside("wrong subgoal", null));

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isTrue();
        assertThat(out.peekRequest(BasicSignals.REPLAN_REQUESTED)).isNotNull();
    }

    @Test
    void guard_setsMismatchAndReplan_whenOutOfScopeButNoUsableBestMatch() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        answers(new ScopeReviewCapability.Outside("wrong subgoal", null));

        CycleContextData out = guard.guard(in);

        assertThat(DerivedFacts.subgoalScopeMismatch(out)).isTrue();
        assertThat(out.peekRequest(BasicSignals.REPLAN_REQUESTED)).isNotNull();
        assertThat(DerivedFacts.scopeOutOfScope(out)).isFalse();
        assertThat(out.bestMatchSubGoalId()).isNull();

        verify(goalPlannerService).getRemainingGoals();
        verify(reviewer).execute(any(), any());
    }

    @Test
    void guard_noops_whenNotOutOfScope_orNoAnswerCouldBeUsed() {
        CycleContextData in = baseCtx()
                .withCurrentSubGoalId("sub-1")
                .withProjectDiff(diffWithChanges())
                .withUnmergedEvolutionWork(true);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());

        // Not out of scope
        answers(new ScopeReviewCapability.Partly("uncertain"));
        CycleContextData out1 = guard.guard(in);
        assertThat(DerivedFacts.scopeOutOfScope(out1)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out1)).isFalse();

        // No usable answer holds nothing back
        answers(new ScopeReviewCapability.Unusable("barely", null));
        CycleContextData out2 = guard.guard(in);
        assertThat(DerivedFacts.scopeOutOfScope(out2)).isFalse();
        assertThat(DerivedFacts.subgoalScopeMismatch(out2)).isFalse();

        verify(goalPlannerService, times(2)).getRemainingGoals();
        verify(reviewer, times(2)).execute(any(), any());
    }
}