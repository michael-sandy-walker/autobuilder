package com.walpro.autobuilder.roles.planner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalSimilarityService;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.goal.AbandonedGoalQueryService;

import com.walpro.autobuilder.agent.planner.PlannerHost;
/**
 * T1-EI: planner-output truncation goal-reactivation regression tests.
 *
 * <p>These tests focus on the reactivation-by-repeated-proposal mechanism:
 * when the planner LLM keeps re-proposing work that's been GIVEN_UP, the matching
 * GIVEN_UP goal accumulates reactivation votes and is auto-reactivated once the
 * vote threshold is crossed.</p>
 */
@ExtendWith(MockitoExtension.class)
class PlannerAgentGoalReactivationTest {

    @Mock private PlannerHost plannerHost;
    @Mock private GoalFixture goalPlannerService;
    @Mock private com.walpro.autobuilder.goal.GoalCommands goalCommands;
    @Mock private com.walpro.autobuilder.goal.GoalProgression goalProgression;
    @Mock private GoalSimilarityService similarityService;
    @Mock private SymbolGroundingService groundingService;
    @Mock private AbandonedGoalQueryService abandonedGoalQueryService;

    private PlannerAgent agent;

    @BeforeEach
    void setUp() {
        lenient().when(groundingService.groundSymbolReferences(anyString(), anySet()))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(abandonedGoalQueryService.findRelatedAbandonedGoals(anyString()))
                .thenReturn(List.of());
        agent = new PlannerAgent(plannerHost, com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService), goalCommands, goalProgression,
                new com.walpro.autobuilder.goal.SubgoalAdoption(com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), goalCommands, similarityService,
                        org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalKindClassifier.class)),
                groundingService, abandonedGoalQueryService);
    }

    @Test
    void firstDedupBlock_registersVote_butDoesNotReactivateYet() {
        CycleContextData ctx = ctxNoSubgoal("cycle-1");
        GoalEntity givenUpMatch = givenUp("g-loans", "Implement loans endpoints");

        PlannerOutcome outcome = outcomeProposing("Implement loans endpoints");
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        stubBlockingDedup("Implement loans endpoints", givenUpMatch);
        when(goalCommands.countReproposal(eq("g-loans"), eq("cycle-1"))).thenReturn(1);

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands).countReproposal("g-loans", "cycle-1");
        verify(goalCommands, never()).reactivateGoal(anyString());
        assertThat(updated.skippedProposalMatches()).containsEntry(
                "Implement loans endpoints", "g-loans");
    }

    @Test
    void voteThresholdCrossed_reactivatesMatchedGoal_andIncrementsCounter() {
        CycleContextData ctx = ctxNoSubgoal("cycle-3");
        GoalEntity givenUpMatch = givenUp("g-loans", "Implement loans endpoints");

        PlannerOutcome outcome = outcomeProposing("Implement loans endpoints");
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        stubBlockingDedup("Implement loans endpoints", givenUpMatch);
        when(goalCommands.countReproposal(eq("g-loans"), eq("cycle-3"))).thenReturn(2);
        when(goalCommands.reactivateGoal("g-loans")).thenReturn(List.of("g-loans"));

        agent.execute(ctx);

        verify(goalCommands).reactivateGoal("g-loans");
        verify(goalCommands).clearReproposals("g-loans");
        verify(goalCommands).incrementGoalMetadataInt("g-loans", com.walpro.autobuilder.goal.GoalWorkingState.REACTIVATIONS);
    }

    @Test
    void failCapReached_doesNotReactivate() {
        CycleContextData ctx = ctxNoSubgoal("cycle-9");
        GoalEntity givenUpMatch = givenUp("g-loans", "Implement loans endpoints");
        givenUpMatch.getMetadata().put(com.walpro.autobuilder.goal.GoalWorkingState.REACTIVATIONS, 2);

        PlannerOutcome outcome = outcomeProposing("Implement loans endpoints");
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        stubBlockingDedup("Implement loans endpoints", givenUpMatch);

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands, never()).reactivateGoal(anyString());
        verify(goalCommands, never()).countReproposal(anyString(), anyString());
        verify(goalCommands).clearReproposals("g-loans");
    }

    @Test
    void explicitSubGoalReactivate_invokesReactivateAndIncrementsCounter() {
        CycleContextData ctx = ctxNoSubgoal("cycle-7");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of());
        when(outcome.reactivateGoalIds()).thenReturn(List.of("g-explicit"));

        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of());
        when(goalCommands.reactivateGoal("g-explicit")).thenReturn(List.of("g-explicit"));
        stubRefreshGoalState(null);

        agent.execute(ctx);

        verify(goalCommands).reactivateGoal("g-explicit");
        verify(goalCommands).clearReproposals("g-explicit");
        verify(goalCommands).incrementGoalMetadataInt("g-explicit", com.walpro.autobuilder.goal.GoalWorkingState.REACTIVATIONS);
    }

    // --- helpers -------------------------------------------------------------

    private CycleContextData ctxNoSubgoal(String cycleName) {
        return CycleContextData.builder()
                .cycleName(cycleName)
                .currentGoalId("root-1")
                .currentGoalDescription("Library REST API")
                .build();
    }

    private PlannerOutcome outcomeProposing(String description) {
        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of(description));
        Map<String, List<String>> criteria = new HashMap<>();
        criteria.put(description, List.of("c1"));
        lenient().when(outcome.goalCriteria()).thenReturn(criteria);
        lenient().when(outcome.reactivateGoalIds()).thenReturn(List.of());
        return outcome;
    }

    private void stubBlockingDedup(String description, GoalEntity givenUpMatch) {
        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of(description));
        when(similarityService.snapshotKnownDescriptions())
                .thenReturn(List.of(givenUpMatch.getDescription()));
        when(similarityService.isDuplicate(eq(description), anyList())).thenReturn(true);
        when(goalPlannerService.getAllGoals()).thenReturn(List.of(givenUpMatch));
        when(similarityService.findGivenUpMatch(eq(description), anyList())).thenReturn(givenUpMatch);
        when(goalPlannerService.getGoalMetadataInt(eq(givenUpMatch), eq("reactivations")))
                .thenReturn(toInt(givenUpMatch.getMetadata().get(com.walpro.autobuilder.goal.GoalWorkingState.REACTIVATIONS)));

        stubRefreshGoalState(null);
    }

    private void stubRefreshGoalState(GoalEntity current) {
        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        lenient().when(root.getId()).thenReturn("root-1");
        lenient().when(root.getDescription()).thenReturn("root");
        lenient().when(goalPlannerService.getRootGoal()).thenReturn(root);
        lenient().when(goalPlannerService.getCurrentSubGoal()).thenReturn(current);
        lenient().when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        lenient().when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());
    }

    private static int toInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static GoalEntity givenUp(String id, String description) {
        GoalEntity g = new GoalEntity(id, description, "role", GoalType.SUBGOAL, null);
        g.setStatus(GoalStatus.GIVEN_UP);
        g.setMetadata(new HashMap<>());
        return g;
    }
}
