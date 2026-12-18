package com.walpro.autobuilder.roles.planner;

import com.walpro.autobuilder.run.goal.GoalView;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.goal.AttemptIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalSimilarityService;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.goal.SubsumptionReason;
import com.walpro.autobuilder.goal.AbandonedGoalQueryService;
import com.walpro.autobuilder.model.MutationAcceptanceState;

import com.walpro.autobuilder.agent.planner.PlannerHost;
@ExtendWith(MockitoExtension.class)
class PlannerAgentTest {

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
        // T4-MD step 3: the cycle settles the pointer where it used to read it; settling answers the stubbed read.
        org.mockito.Mockito.lenient().when(goalProgression.settleCurrentSubGoal())
                .thenAnswer(call -> goalPlannerService.getCurrentSubGoal());
        // T2-DC: default grounding behaviour — no rewrite, no symbols flagged. Tests that
        // exercise the T2-DC behaviour stub these explicitly. lenient() so unused-stub strict
        // mode doesn't fail tests that don't trigger grounding.
        lenient().when(groundingService.groundSymbolReferences(anyString(), anySet()))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(abandonedGoalQueryService.findRelatedAbandonedGoals(anyString()))
                .thenReturn(List.of());
        agent = new PlannerAgent(plannerHost, com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService), goalCommands, goalProgression,
                new com.walpro.autobuilder.goal.SubgoalAdoption(com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), goalCommands, similarityService,
                        org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalKindClassifier.class)), groundingService, abandonedGoalQueryService);
    }

    /** T2-EU: builds a goal whose only interesting properties are status and description. */
    private static GoalEntity goalWith(GoalStatus status, String description) {
        GoalEntity g = org.mockito.Mockito.spy(new GoalEntity());
        lenient().when(g.getStatus()).thenReturn(status);
        lenient().when(g.getDescription()).thenReturn(description);
        lenient().when(g.getMergeCount()).thenReturn(0);
        return g;
    }

    /** As {@link #dedupListFor(List, List, String)}, with a {@code #SubGoalRemove} in the same response. */
    private List<String> dedupListForWithRemoval(List<GoalView> allGoals, List<String> graphDescriptions,
                                                 String proposed, GoalEntity removed) {
        lenient().when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(removed));
        return dedupListFor(allGoals, graphDescriptions, proposed, List.of(removed.getId()));
    }

    private List<String> dedupListFor(List<GoalView> allGoals, List<String> graphDescriptions,
                                      String proposed) {
        return dedupListFor(allGoals, graphDescriptions, proposed, List.of());
    }

    /** Runs one planning cycle proposing {@code proposed} and returns the dedup reference list used. */
    private List<String> dedupListFor(List<GoalView> allGoals, List<String> graphDescriptions,
                                      String proposed, List<String> goalsToRemove) {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1").currentGoalDescription("root desc").build();
        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of(proposed));
        lenient().when(outcome.goalsToRemove()).thenReturn(goalsToRemove);
        lenient().when(outcome.message()).thenReturn("m");
        lenient().when(outcome.goalCriteria()).thenReturn(Map.of());
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of(proposed));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(graphDescriptions);
        when(goalPlannerService.getAllGoals()).thenReturn(allGoals);
        lenient().when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        lenient().when(root.getId()).thenReturn("root-1");
        lenient().when(root.getDescription()).thenReturn("root desc");
        lenient().when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        lenient().when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        if (goalsToRemove.isEmpty()) {
            lenient().when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        }
        lenient().when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        agent.execute(ctx);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> known = ArgumentCaptor.forClass(List.class);
        verify(similarityService).isDuplicate(eq(proposed), known.capture());
        return known.getValue();
    }

    /**
     * T4-CQ: a subgoal is narrower than its root by construction, so resembling the root is not
     * duplicating it. The adopted project's specification named every route and parameter, and
     * the asymmetric metric scored each well-grounded item near 1.0 against it.
     */
    @Test
    void theRootIsNotADuplicateCandidateForItsOwnSubgoals() {
        List<String> known = dedupListFor(
                List.of(goalWith(GoalStatus.ACTIVE, "Add a test for GET /widgets/count")),
                List.of("root desc", "Add a test for GET /widgets/count"),
                "Add a test for GET /widgets/sum");

        assertThat(known).doesNotContain("root desc").contains("Add a test for GET /widgets/count");
    }

    @Test
    void theMetricScoresASubgoalAgainstASpecificationThatContainsItsWords() {
        // Why the root had to leave the reference set: invented wording, same shape as the field case.
        String spec = "OBJECTIVE: every route this service serves is covered by a test. Its routes: "
                + "GET /widgets/sum?left=&right= and GET /widgets/count?of= . A test must exercise the "
                + "route, observe the answer and assert the actual status code and response body.";
        String item = "Add a test that exercises GET /widgets/sum with left and right, asserting the "
                + "actual observed status code and response body";
        float score = new com.walpro.autobuilder.goal.GoalSimilarityService(null).similarity(item, spec);
        assertThat(score).as("an item made of the specification's own words").isGreaterThanOrEqualTo(0.88f);
    }

    @Test
    void retiredGoalDoesNotBlockItsOwnReplacement() {
        // Field defect, run 2026-07-27_20-33-22: the planner did exactly what its prompt
        // prescribes for a stuck subgoal — #SubGoalRemove then #SubGoalAppend with the correct
        // repair and correct criteria — and both replacements were skipped as "similar" to the
        // goal retired microseconds earlier in the same response. "pruned 1, proposing 2" netted
        // zero, and the artifact went on answering 500 where the spec wants 400.
        String retired = "Refactor BookController to handle validation exceptions and return HTTP 400";
        GoalEntity retiredGoal = goalWith(GoalStatus.SUBSUMED, retired);
        lenient().when(retiredGoal.getId()).thenReturn("g-retired");

        List<String> known = dedupListForWithRemoval(
                List.of(retiredGoal, goalWith(GoalStatus.ACTIVE, "Implement GET /books")),
                // findAllDescriptions() is status-blind — it returns the retired goal too.
                List.of(retired, "Implement GET /books"),
                retired, retiredGoal);

        assertThat(known).doesNotContain(retired);
        assertThat(known).contains("Implement GET /books");
    }

    @Test
    void aSubgoalWhoseWorkIsDoneIsNotPrunedAsSuperseded() {
        // T4-DY, run 2026-09-29_12-49-16: the main work item merged twice, the run ended at 16/16, and the
        // planner pruned it as "superseded by replanning". Asked first, the planner service fulfils it.
        GoalEntity done = goalWith(GoalStatus.ACTIVE, "Extend Quill.answer() to dry the ink");
        lenient().when(done.getId()).thenReturn("g-done");
        when(goalProgression.fulfilledInsteadOfPruned(eq("g-done"), any())).thenReturn(true);
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1").currentGoalDescription("root desc").build();
        PlannerOutcome outcome = mock(PlannerOutcome.class);
        lenient().when(outcome.updated()).thenReturn(true);
        lenient().when(outcome.newGoals()).thenReturn(List.of());
        lenient().when(outcome.goalsToRemove()).thenReturn(List.of("g-done"));
        lenient().when(outcome.message()).thenReturn("m");
        lenient().when(outcome.goalCriteria()).thenReturn(Map.of());
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);
        lenient().when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of());
        lenient().when(goalPlannerService.getAllGoals()).thenReturn(List.of(done));
        lenient().when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(done));
        lenient().when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());
        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        lenient().when(root.getId()).thenReturn("root-1");
        lenient().when(root.getDescription()).thenReturn("root desc");
        lenient().when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        agent.execute(ctx);

        verify(goalProgression).fulfilledInsteadOfPruned(eq("g-done"), any());
        verify(goalProgression, never()).transitionGoal(eq("g-done"), any(), any(), any());
    }

    @Test
    void aGoalRetiredInAnEARLIERResponseStillBlocks() {
        // Field regression 2026-07-28: the first cut excluded EVERY SUBSUMED description, which
        // cannot distinguish "the goal I retired moments ago, whose replacement I am proposing"
        // from "something retired long ago". 8 of 18 active goals came back ≥0.88 similar to a
        // SUBSUMED one, two at 1.0000 — verbatim re-proposals readmitted as live backlog, the
        // backlog stopped emptying, and closure was never re-attempted after minute 4.
        String retiredEarlier = "Implement the POST /members endpoint with email validation";

        List<String> known = dedupListFor(
                List.of(goalWith(GoalStatus.SUBSUMED, retiredEarlier)),
                List.of(retiredEarlier),
                retiredEarlier);   // proposed WITHOUT a #SubGoalRemove for it in this response

        assertThat(known).contains(retiredEarlier);
    }

    @Test
    void aDescriptionStillHeldByALiveGoalKeepsBlocking() {
        // The exclusion is only safe because a SUBSUMED goal handed its obligation elsewhere. If
        // some non-terminal goal still carries the same description, that one is doing the
        // blocking and must keep doing it.
        String shared = "Implement POST /books validation";

        List<String> known = dedupListFor(
                List.of(goalWith(GoalStatus.SUBSUMED, shared),
                        goalWith(GoalStatus.ACTIVE, shared)),
                List.of(shared),
                "Implement POST /books validation now");

        assertThat(known).contains(shared);
    }

    @Test
    void registerPlanningCallback_registersPlanIntoCallback() {
        agent.registerPlanningCallback();
        verify(goalProgression).setPlanningCallback(any());
    }

    @Test
    void execute_injectsNonDuplicateGoalsUnderRootWhenNoCurrentSubGoal() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentGoalDescription("root desc")
                .build();

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("First goal", "Duplicate goal"));
        when(outcome.message()).thenReturn("message");
        when(outcome.goalCriteria()).thenReturn(Map.of("First goal", List.of("Returns HTTP 201")));

        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);

        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("First goal", "Duplicate goal"));

        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(eq("First goal"), anyList())).thenReturn(false);
        when(similarityService.isDuplicate(eq("Duplicate goal"), anyList())).thenReturn(true);

        // refreshGoalState: keep it simple
        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("root desc");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.plannerOutcome()).isSameAs(outcome);
        assertThat(updated.lastPlannerOutcome()).isSameAs(outcome);

        // Root injection (no parent)
        verify(goalCommands).addSubGoal(anyString(), eq("First goal"), eq(true), atRoot(), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), eq("Duplicate goal"), anyBoolean(), atRoot(), eq("planner"), isNull());

        verify(similarityService).isDuplicate(eq("First goal"), anyList());
        verify(similarityService).isDuplicate(eq("Duplicate goal"), anyList());

        verify(plannerHost).evolveGraph(any(CycleContextData.class), eq(outcome));

        // Replan atomicity: the prune-then-inject region must be bracketed so
        // autoCompleteRootIfSatisfied defers while the active set is transiently empty.
        var order = inOrder(goalProgression);
        order.verify(goalProgression).beginPlanning();
        order.verify(goalProgression).endPlanning();
    }

    @Test
    void execute_injectsNonDuplicateGoalsUnderCurrentSubGoalWhenPresent() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-1")
                .build();

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Nested 1", "Nested 2"));
        when(outcome.goalCriteria()).thenReturn(Map.of(
                "Nested 1", List.of("criterion 1"),
                "Nested 2", List.of("criterion 2")));

        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);

        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("Nested 1", "Nested 2"));

        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        GoalEntity current = org.mockito.Mockito.spy(new GoalEntity());
        when(current.getId()).thenReturn("sub-1");
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(current);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        agent.execute(ctx);

        verify(goalCommands).addSubGoal(anyString(), eq("Nested 1"), eq(true), eq("sub-1"), eq("planner"), isNull());
        verify(goalCommands).addSubGoal(anyString(), eq("Nested 2"), eq(false), eq("sub-1"), eq("planner"), isNull());
    }

    @Test
    void execute_skipsInjectionWhenOutcomeNotUpdated_butStillEvolvesGraph() {
        CycleContextData ctx = CycleContextData.builder().build();

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);

        // refreshGoalState stubs
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        agent.execute(ctx);

        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), atRoot(), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), any(), eq("planner"), isNull());
        verify(similarityService, never()).isDuplicate(anyString());

        verify(plannerHost).evolveGraph(any(CycleContextData.class), eq(outcome));
    }

    /**
     * T1-GU: the AUTHORED stamp travels with the criteria it indexes. Refreshed alone, a newly current subgoal's
     * criteria were read with the previous subgoal's indices (2026-11-17: 5 of 5 stamped, [1] shown advisory).
     */
    @Test
    void execute_refreshesTheAuthoredIndicesWithTheCriteriaOfTheNowCurrentSubgoal() {
        CycleContextData ctx = CycleContextData.builder()
                .currentSubGoalId("previous")
                .currentSubGoalCriteria(List.of("previous A", "previous B"))
                .currentSubGoalAuthoredCriteria(java.util.Set.of(1))
                .build();

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);

        GoalEntity now = new GoalEntity("now", "the build-fix subgoal", null, null, "root-1");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(now, "acceptanceCriteria", List.of("Create X.java", "Create Y.java", "it compiles"));
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(now, "criteriaBinding", Map.of("1", "AUTHORED", "2", "AUTHORED", "3", "AUTHORED"));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(now);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.currentSubGoalCriteria()).containsExactly("Create X.java", "Create Y.java", "it compiles");
        assertThat(updated.currentSubGoalAuthoredCriteria()).containsExactly(1, 2, 3);
    }

    @Test
    void execute_whenThrottledButStrongReplan_injectsGoalsConsumesReplanKeepsThrottle() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.0)))
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "recovery", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.1)));

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("New goal"));
        when(outcome.message()).thenReturn("replan");
        when(outcome.goalCriteria()).thenReturn(Map.of("New goal", List.of("criterion")));

        when(plannerHost.plan(any())).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of("New goal"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(eq("New goal"), anyList())).thenReturn(false);

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData updated = agent.execute(ctx);

        // Goal was injected despite throttle
        verify(goalCommands).addSubGoal(anyString(), eq("New goal"), eq(true), atRoot(), eq("planner"), isNull());
        // REPLAN_REQUESTED was consumed; PLANNING_THROTTLED remains (not cleared by override)
        assertThat(updated.hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isFalse();
        assertThat(updated.hasOpenRequest(BasicSignals.PLANNING_THROTTLED)).isTrue();
    }

    @Test
    void execute_whenPlanningThrottled_doesNotInjectGoals_butStillEvolvesGraphAndAttachesOutcome() {
        PlannerOutcome outcome = mock(PlannerOutcome.class);
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.1)));

        when(plannerHost.plan(any())).thenReturn(outcome);

        // refreshGoalState stubs
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), atRoot(), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), any(), eq("planner"), isNull());
        verify(similarityService, never()).isDuplicate(anyString());

        verify(plannerHost).evolveGraph(any(CycleContextData.class), eq(outcome));
        verify(goalCommands, never()).sanitizeProposedSubGoals(anyList());
        assertThat(updated.plannerOutcome()).isSameAs(outcome);
        assertThat(updated.lastPlannerOutcome()).isSameAs(outcome);
    }

    /**
     * The fallback names the goal tree that EXISTS. It used to invent
     * {@code bootstrap-project-structure} / {@code create-basic-structure}, ids nothing ever
     * creates, and the next thing to treat one as a parent threw {@code Parent goal not found} —
     * the failure {@code AutobuilderService}'s {@code awaitingGoal} field documents as how the
     * first adopted run died at boot, and the one a cross-lineage rewind hit from the other side
     * on 2026-09-14 (179 cycles started, nine finished, no mutation ever proposed).
     */
    @Test
    void execute_whenNoCurrentAndNoRemaining_fallsBackToTheRealRootGoal() {
        CycleContextData ctx = CycleContextData.builder()
                .evaluationFeedback("keep this")
                .recommendation("and this")
                .build();

        GoalEntity root = new GoalEntity("goal-real-root", "Evolve the application",
                "system", GoalType.GOAL, null);
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of()); // triggers fallback
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.currentGoalId()).isEqualTo("goal-real-root");
        // No invented subgoal: injection then goes under the root rather than under a stranger.
        assertThat(updated.currentSubGoalId()).isNull();
        assertThat(updated.evaluationFeedback()).isEqualTo("keep this");
        assertThat(updated.recommendation()).isEqualTo("and this");
    }

    /**
     * And where there is no tree at all, it invents nothing. A placeholder is only safe somewhere
     * nothing resolves it, and every consumer here resolves it.
     */
    @Test
    void execute_whenThereIsNoGoalTreeAtAll_inventsNoIds() {
        CycleContextData ctx = CycleContextData.builder()
                .evaluationFeedback("keep this")
                .build();

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.currentGoalId()).isNull();
        assertThat(updated.currentSubGoalId()).isNull();
    }

    @Test
    void planInto_withUnknownParentDoesNothing() {
        String parentId = "unknown";
        when(goalPlannerService.getGoalById(parentId)).thenReturn(null);

        agent.planInto(CycleContextData.builder().build(), parentId);

        verify(plannerHost, never()).plan(any());
        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), any(), eq("planner"), isNull());
    }

    @Test
    void planInto_whenThrottled_injectsGoalsIgnoringThrottle() {
        // planInto() is a lifecycle callback, not demand-driven planning.
        // PLANNING_THROTTLED must not block it — the throttle signal is stale at the point
        // planInto() is called (set at cycle start, before completions are applied).
        String parentId = "goal-parent";
        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent");

        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);
        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Integration tests"));
        when(outcome.goalCriteria()).thenReturn(Map.of("Integration tests", List.of("tests pass")));
        when(plannerHost.plan(any())).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of("Integration tests"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(eq("Integration tests"), anyList())).thenReturn(false);

        CycleContextData throttledCtx = CycleContextData.builder()
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.0)));

        agent.planInto(throttledCtx, parentId);

        verify(goalCommands).addSubGoal(anyString(), eq("Integration tests"), eq(true), eq(parentId), eq("planner"), isNull());
    }

    @Test
    void planInto_withNullCtx_buildsPlanningContextWithAttemptIdsAndDescriptions() {
        String parentId = "goal-parent";
        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent desc");
        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);

        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root desc");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        agent.planInto(null, parentId);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(plannerHost).plan(captor.capture());

        CycleContextData planningCtx = captor.getValue();
        assertThat(planningCtx.currentGoalId()).isEqualTo("root-1");
        assertThat(planningCtx.currentSubGoalId()).isEqualTo(parentId);
        assertThat(planningCtx.currentGoalDescription()).isEqualTo("Root desc");
        assertThat(planningCtx.currentSubGoalDescription()).isEqualTo("Parent desc");
        assertThat(planningCtx.lastAttemptId()).isEqualTo("attempt-1");
        assertThat(planningCtx.parentAttemptId()).isEqualTo("attempt-parent");
    }

    @Test
    void planInto_injectsNestedSubGoalsUnderParent_skipsDuplicates_andUsesSanitizedList() {
        String parentId = "goal-parent";

        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent description");
        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);

        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-goal");
        when(root.getDescription()).thenReturn("Root goal");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        // T2-DC refactor: production sanitizeProposedSubGoals is whitespace/length normalisation
        // only — it does not rename strings — so criteria are keyed by the same names that appear
        // in newGoals(). Tests now mirror that. Sanitize is still invoked (and order may vary);
        // dedup is verified via similarityService.
        when(outcome.newGoals()).thenReturn(List.of("Goal A", "Goal B", "Goal dup"));
        when(outcome.goalCriteria()).thenReturn(Map.of(
                "Goal A", List.of("criterion A"),
                "Goal B", List.of("criterion B")));

        when(plannerHost.plan(any(CycleContextData.class))).thenReturn(outcome);

        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("Goal A", "Goal dup", "Goal B"));

        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(eq("Goal A"), anyList())).thenReturn(false);
        when(similarityService.isDuplicate(eq("Goal dup"), anyList())).thenReturn(true);
        when(similarityService.isDuplicate(eq("Goal B"), anyList())).thenReturn(false);

        agent.planInto(CycleContextData.builder().build(), parentId);

        verify(goalCommands).addSubGoal(anyString(), eq("Goal A"), eq(true), eq(parentId), eq("planner"), isNull());
        verify(goalCommands).addSubGoal(anyString(), eq("Goal B"), eq(false), eq(parentId), eq("planner"), isNull());

        verify(goalCommands, never()).addSubGoal(anyString(), eq("Goal dup"), anyBoolean(), any(), eq("planner"), isNull());

        verify(plannerHost).evolveGraph(any(CycleContextData.class), eq(outcome));
    }

    @Test
    void planInto_withNonNullCtx_overwritesPlanningScopeFields() {
        String parentId = "goal-parent";
        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent desc");
        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);

        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root desc");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        // ctx contains "wrong" scope fields
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("WRONG")
                .currentGoalDescription("WRONG")
                .currentSubGoalId("WRONG")
                .currentSubGoalDescription("WRONG")
                .build();

        agent.planInto(ctx, parentId);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(plannerHost).plan(captor.capture());

        CycleContextData planningCtx = captor.getValue();
        assertThat(planningCtx.currentGoalId()).isEqualTo("root-1");
        assertThat(planningCtx.currentGoalDescription()).isEqualTo("Root desc");
        assertThat(planningCtx.currentSubGoalId()).isEqualTo(parentId);
        assertThat(planningCtx.currentSubGoalDescription()).isEqualTo("Parent desc");
        assertThat(planningCtx.lastAttemptId()).isEqualTo("attempt-1");
        assertThat(planningCtx.parentAttemptId()).isEqualTo("attempt-parent");
    }

    @Test
    void execute_whenPlanningThrottled_evolvesGraphWithRefreshedState() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentGoalDescription("root-desc-original")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.1)));

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(plannerHost.plan(any())).thenReturn(outcome);

        // refreshGoalState would change descriptions if root/current exist
        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("root-desc-refreshed");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData updated = agent.execute(ctx);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(plannerHost).evolveGraph(captor.capture(), eq(outcome));

        // should be the refreshed planning context (not original)
        assertThat(captor.getValue()).isSameAs(updated);
        assertThat(captor.getValue().currentGoalDescription()).isEqualTo("root-desc-refreshed");
    }

    @Test
    void planInto_preservesSignalsFromCtxWhileOverwritingScopeFields() {
        String parentId = "goal-parent";
        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent desc");
        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);

        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root desc");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
//        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("WRONG")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 0.5, "kept", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(0.5, 0.1)));

        agent.planInto(ctx, parentId);

        ArgumentCaptor<CycleContextData> captor = ArgumentCaptor.forClass(CycleContextData.class);
        verify(plannerHost).plan(captor.capture());

        CycleContextData planningCtx = captor.getValue();
        assertThat(planningCtx.currentGoalId()).isEqualTo("root-1"); // overwritten
        assertThat(planningCtx.hasOpenRequest(BasicSignals.PLANNING_THROTTLED)).isTrue(); // preserved
    }

    @Test
    void execute_whenScopeOutOfScope_andBestMatchPresent_activatesSubGoalAndClearsSignal() {
        String currentSubId = "sub-current";
        String bestMatchId = "sub-best";

        GoalEntity bestMatch = org.mockito.Mockito.spy(new GoalEntity());
        when(bestMatch.getId()).thenReturn(bestMatchId);
        when(bestMatch.getDescription()).thenReturn("Best match description");

        when(goalCommands.activateSubGoal(bestMatchId, "planner: scope repair")).thenReturn(true);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(bestMatch);
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData ctx = CycleContextData.builder()
                .currentSubGoalId(currentSubId)
                .build()
                .withScopeGuardResult(com.walpro.autobuilder.run.ScopeGuardResult.OUT_OF_SCOPE)
                .withBestMatchSubGoalId(bestMatchId);

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands).activateSubGoal(bestMatchId, "planner: scope repair");
        assertThat(DerivedFacts.scopeOutOfScope(updated)).isFalse();
        assertThat(updated.bestMatchSubGoalId()).isNull();
        assertThat(updated.currentSubGoalId()).isEqualTo(bestMatchId);
        assertThat(updated.currentSubGoalDescription()).isEqualTo("Best match description");
    }

    @Test
    void execute_whenScopeOutOfScope_andActivationFails_clearsSignalWithoutSwitchingId() {
        String currentSubId = "sub-current";
        String bestMatchId = "sub-best";

        when(goalCommands.activateSubGoal(bestMatchId, "planner: scope repair")).thenReturn(false);
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")  // needed to bypass ensureFallbackGoalState
                .currentSubGoalId(currentSubId)
                .build()
                .withScopeGuardResult(com.walpro.autobuilder.run.ScopeGuardResult.OUT_OF_SCOPE)
                .withBestMatchSubGoalId(bestMatchId);

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands).activateSubGoal(bestMatchId, "planner: scope repair");
        assertThat(DerivedFacts.scopeOutOfScope(updated)).isFalse();
        assertThat(updated.bestMatchSubGoalId()).isNull();
        // id not changed because activation failed
        assertThat(updated.currentSubGoalId()).isEqualTo(currentSubId);
    }

    @Test
    void execute_whenScopeOutOfScope_andNoBestMatch_clearsSignalWithoutActivating() {
        String currentSubId = "sub-current";

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(false);
        when(plannerHost.plan(any())).thenReturn(outcome);

        CycleContextData ctx = CycleContextData.builder()
                .currentSubGoalId(currentSubId)
                .build()
                .withScopeGuardResult(com.walpro.autobuilder.run.ScopeGuardResult.OUT_OF_SCOPE);
        // bestMatchSubGoalId is null (not set)

        CycleContextData updated = agent.execute(ctx);

        verify(goalCommands, never()).activateSubGoal(anyString(), anyString());
        assertThat(DerivedFacts.scopeOutOfScope(updated)).isFalse();
        assertThat(updated.bestMatchSubGoalId()).isNull();
    }

    @Test
    void execute_whenOutcomeHasGoalsToRemove_marksMatchingGoalsGivenUp() {
        GoalEntity toRemove = org.mockito.Mockito.spy(new GoalEntity());
        when(toRemove.getId()).thenReturn("sub-obsolete");
        when(toRemove.getDescription()).thenReturn("Obsolete goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Obsolete goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        // First call: before removal; second call: after marking given up the current is no longer given up
        GoalEntity currentAfterRemoval = org.mockito.Mockito.spy(new GoalEntity());
        when(currentAfterRemoval.getStatus()).thenReturn(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(currentAfterRemoval);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(toRemove));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-obsolete")
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-obsolete"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void execute_whenGoalToRemoveIsId_marksMatchingGoalGivenUpById() {
        GoalEntity toRemove = org.mockito.Mockito.spy(new GoalEntity());
        when(toRemove.getId()).thenReturn("goal-abc-123");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("goal-abc-123")); // ID, not description
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity currentAfterRemoval = org.mockito.Mockito.spy(new GoalEntity());
        when(currentAfterRemoval.getStatus()).thenReturn(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(currentAfterRemoval);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(toRemove));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("goal-abc-123"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void execute_whenGoalToRemoveNotFound_logsWarnAndSkips() {
        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Nonexistent goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity unrelated = org.mockito.Mockito.spy(new GoalEntity());
        when(unrelated.getDescription()).thenReturn("Something else");

        GoalEntity current = org.mockito.Mockito.spy(new GoalEntity());
        when(current.getStatus()).thenReturn(com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(current);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(unrelated));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build();

        agent.execute(ctx);

        verify(goalProgression, never()).transitionGoal(anyString(), eq(GoalStatus.SUBSUMED), any(), any());
    }

    @Test
    void execute_doesNotReInjectGivenUpGoalThatHadMerges() {
        // T1-BT: a GIVEN_UP goal with mergeCount > 0 was pruned after successful work.
        // It is excluded from snapshotKnownDescriptions() (which skips GIVEN_UP), so the
        // standard isDuplicate check misses it. buildKnownDescriptions() adds it back so the
        // re-injection is blocked by the isDuplicate guard.
        GoalEntity prunedWithMerge = new GoalEntity("pruned-1", "Implement POST /books", "role", GoalType.SUBGOAL, "root-1");
        prunedWithMerge.getMetadata().put(com.walpro.autobuilder.goal.GoalWorkingState.MERGES, 1);
        prunedWithMerge.setStatus(GoalStatus.GIVEN_UP);

        GoalEntity root = new GoalEntity("root-1", "root goal", "role", GoalType.GOAL, null);

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Implement POST /books"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalPlannerService.getRootGoal()).thenReturn(root);

        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());
        when(goalPlannerService.getAllGoals()).thenReturn(List.of(root, prunedWithMerge));
        when(goalCommands.sanitizeProposedSubGoals(any())).thenAnswer(inv -> inv.getArgument(0));
        // snapshotKnownDescriptions returns nothing (GIVEN_UP excluded from graph query)
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        // isDuplicate returns true when the pruned description is in the known list
        when(similarityService.isDuplicate(eq("Implement POST /books"), argThat(list -> list.contains("Implement POST /books"))))
                .thenReturn(true);

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build();

        agent.execute(ctx);

        verify(goalCommands, never()).addSubGoal(anyString(), eq("Implement POST /books"), anyBoolean(), atRoot(), eq("planner"), isNull());
    }

    @Test
    void execute_whenRemovedGoalWasCurrent_advancesToNextActiveSubgoal() {
        GoalEntity givenUpGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUpGoal.getId()).thenReturn("sub-current");
        when(givenUpGoal.getDescription()).thenReturn("Current goal");
        when(givenUpGoal.getStatus()).thenReturn(com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP);

        GoalEntity nextGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(nextGoal.getId()).thenReturn("sub-next");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Current goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(givenUpGoal))  // before removal (for matching)
                .thenReturn(List.of(nextGoal));      // after removal (for advancement)
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUpGoal);
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-current")
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-current"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
        verify(goalCommands).setCurrentSubGoal("sub-next");
    }

    @Test
    void execute_whenRemovalAdvancesSubgoal_clearsStaleSubgoalExhausted() {
        // T1-BV: SUBGOAL_EXHAUSTED was raised for "sub-old". The planner removes it,
        // advancing to "sub-next". The stale signal must be cleared so the new subgoal
        // is not immediately given up by deriveCycleResult.
        GoalEntity givenUpGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUpGoal.getId()).thenReturn("sub-old");
        when(givenUpGoal.getDescription()).thenReturn("Old goal");
        when(givenUpGoal.getStatus()).thenReturn(GoalStatus.GIVEN_UP);

        GoalEntity nextGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(nextGoal.getId()).thenReturn("sub-next");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Old goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        // First call: inside processRemovals (for matching) → givenUpGoal still listed
        // Second call: inside processRemovals (advancement stream) → nextGoal
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(givenUpGoal))
                .thenReturn(List.of(nextGoal));

        // First call: processRemovals GIVEN_UP check → givenUpGoal
        // Subsequent calls (our new fix + refreshGoalState) → nextGoal
        when(goalPlannerService.getCurrentSubGoal())
                .thenReturn(givenUpGoal)
                .thenReturn(nextGoal);

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-old")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.SUBGOAL_EXHAUSTED, 0.8, "exhaustion-detector", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(0.8, 0.05)));

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.hasOpenRequest(BasicSignals.SUBGOAL_EXHAUSTED)).isFalse();
    }

    @Test
    void execute_whenRemovalAdvancesSubgoal_clearsStaleStagnation() {
        // T1-BX: STAGNATION was raised for "sub-old". The planner removes it,
        // advancing to "sub-next". The stale signal must be cleared so Rule C in
        // GoalExhaustionDetector does not fire immediately on the new subgoal.
        GoalEntity givenUpGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUpGoal.getId()).thenReturn("sub-old");
        when(givenUpGoal.getDescription()).thenReturn("Old goal");
        when(givenUpGoal.getStatus()).thenReturn(GoalStatus.GIVEN_UP);

        GoalEntity nextGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(nextGoal.getId()).thenReturn("sub-next");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Old goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        // First call: inside processRemovals (for matching) → givenUpGoal still listed
        // Second call: inside processRemovals (advancement stream) → nextGoal
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(givenUpGoal))
                .thenReturn(List.of(nextGoal));

        // First call: processRemovals GIVEN_UP check → givenUpGoal
        // Subsequent calls (our new fix + refreshGoalState) → nextGoal
        when(goalPlannerService.getCurrentSubGoal())
                .thenReturn(givenUpGoal)
                .thenReturn(nextGoal);

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-old")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.STAGNATION, 0.8, "exhaustion-detector", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(0.8, 0.05)));

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.hasOpenRequest(BasicSignals.STAGNATION)).isFalse();
    }

    // ── T2-BU: subgoals without criteria are skipped ──────────────────────────

    @Test
    void execute_skipsSubgoalWithNoCriteria_doesNotAddToGoalStore() {
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .build();

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Subgoal with criteria", "Subgoal no criteria"));
        when(outcome.message()).thenReturn("msg");
        // only first goal has criteria
        when(outcome.goalCriteria()).thenReturn(Map.of("Subgoal with criteria", List.of("Returns HTTP 200")));

        when(plannerHost.plan(any())).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("Subgoal with criteria", "Subgoal no criteria"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        agent.execute(ctx);

        verify(goalCommands).addSubGoal(anyString(), eq("Subgoal with criteria"), eq(true), atRoot(), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), eq("Subgoal no criteria"), anyBoolean(), atRoot(), eq("planner"), isNull());
    }

    @Test
    void execute_whenAllGoalsGivenUpAfterRemoval_injectsUnderDeadParentNotAtRoot() {
        // T1-CP: planner removes the only remaining subgoal → no next sibling → the
        // currentSubGoalId pointer stays on the just-pruned GIVEN_UP goal.  New goals
        // proposed in the same response must be nested under the dead parent (preserving
        // root completion ratio), NOT injected at root level.

        GoalEntity givenUpGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUpGoal.getId()).thenReturn("sub-pruned");
        when(givenUpGoal.getDescription()).thenReturn("Stagnant subgoal");
        when(givenUpGoal.getStatus()).thenReturn(GoalStatus.GIVEN_UP);

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Stagnant subgoal"));
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Fresh replacement"));
        when(outcome.goalCriteria()).thenReturn(Map.of("Fresh replacement", List.of("GET /items returns 200")));
        when(outcome.message()).thenReturn("Replaced stagnant goal");
        when(plannerHost.plan(any())).thenReturn(outcome);

        // first call: processRemovals match loop; second: advancement stream (empty → all given up);
        // third: remainingCount check after removals
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(givenUpGoal))
                .thenReturn(List.of())
                .thenReturn(List.of());

        // getCurrentSubGoal: pointer is NOT advanced because there is no next sibling,
        // so it still returns the GIVEN_UP goal after removal
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUpGoal);

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of("Fresh replacement"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-pruned")
                .build();

        agent.execute(ctx);

        // T1-CP: must inject under the GIVEN_UP parent (4-arg), never at root level (3-arg)
        verify(goalCommands).addSubGoal(anyString(), eq("Fresh replacement"), eq(true), eq("sub-pruned"), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), eq("Fresh replacement"), anyBoolean(), atRoot(), eq("planner"), isNull());
    }

    /**
     * T1-HQ: the sibling of the T1-CP case above, with the pruned current subgoal FULFILLED (its criteria held) rather
     * than given up. Run 2026-12-08_00-23-10 nested the spec's Book endpoints under such a subgoal ("investigate
     * risky-deletion") and T4-FK re-opened it to hold them. Fulfilled work is not being replaced: the new subgoal goes to
     * its level -- here the root.
     */
    @Test
    void execute_whenTheCurrentSubgoalWasFulfilledNotGivenUp_injectsAtItsLevelNotUnderIt() {
        GoalEntity fulfilled = org.mockito.Mockito.spy(new GoalEntity());
        when(fulfilled.getId()).thenReturn("sub-done");
        when(fulfilled.getDescription()).thenReturn("Investigate the flagged deletion");
        when(fulfilled.getStatus()).thenReturn(GoalStatus.COMPLETED);
        when(fulfilled.getParentId()).thenReturn("root-1");
        when(goalPlannerService.getGoalById("sub-done")).thenReturn(fulfilled);

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Investigate the flagged deletion"));
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Implement GET /books"));
        when(outcome.goalCriteria()).thenReturn(Map.of("Implement GET /books", List.of("GET /books returns 200")));
        when(outcome.message()).thenReturn("Next endpoint");
        when(plannerHost.plan(any())).thenReturn(outcome);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(fulfilled)).thenReturn(List.of()).thenReturn(List.of());
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(fulfilled);
        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());
        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of("Implement GET /books"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);
        CycleContextData ctx = CycleContextData.builder().currentGoalId("root-1").currentSubGoalId("sub-done").build();

        agent.execute(ctx);

        verify(goalCommands).addSubGoal(anyString(), eq("Implement GET /books"), anyBoolean(), eq("root-1"), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), eq("Implement GET /books"), anyBoolean(), eq("sub-done"), eq("planner"), isNull());
        verify(goalPlannerService).setCurrentCycleContext(ctx);
    }

    @Test
    void planInto_skipsSubgoalWithNoCriteria_doesNotAddToGoalStore() {
        String parentId = "goal-parent";
        GoalEntity parent = org.mockito.Mockito.spy(new GoalEntity());
        when(parent.getId()).thenReturn(parentId);
        when(parent.getDescription()).thenReturn("Parent");
        when(goalPlannerService.getGoalById(parentId)).thenReturn(parent);
        when(goalCommands.ensureAttemptIdsFor(parentId))
                .thenReturn(new AttemptIds("attempt-1", "attempt-parent"));

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Has criteria", "No criteria"));
        when(outcome.goalCriteria()).thenReturn(Map.of("Has criteria", List.of("* GET /items returns 200")));

        when(plannerHost.plan(any())).thenReturn(outcome);
        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("Has criteria", "No criteria"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        agent.planInto(CycleContextData.builder().build(), parentId);

        verify(goalCommands).addSubGoal(anyString(), eq("Has criteria"), eq(true), eq(parentId), eq("planner"), isNull());
        verify(goalCommands, never()).addSubGoal(anyString(), eq("No criteria"), anyBoolean(), any(), eq("planner"), isNull());
    }

    @Test
    void execute_clearsEvolutionFingerprintsWhenInjectingAtRoot() {
        // T1-CH: when T1-CA fires (backlog empty + current subgoal GIVEN_UP → inject at root),
        // the returned context must have null lastEvolutionFingerprint and
        // lastEvaluatedEvolutionFingerprint so the scope guard does not compare new subgoal
        // descriptions against the dead subgoal's stale diff.

        GoalEntity givenUpGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUpGoal.getId()).thenReturn("sub-pruned");
        when(givenUpGoal.getDescription()).thenReturn("Stagnant subgoal");
        when(givenUpGoal.getStatus()).thenReturn(GoalStatus.GIVEN_UP);

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Stagnant subgoal"));
        when(outcome.updated()).thenReturn(true);
        when(outcome.newGoals()).thenReturn(List.of("Fresh replacement"));
        when(outcome.goalCriteria()).thenReturn(Map.of("Fresh replacement", List.of("GET /items returns 200")));
        when(outcome.message()).thenReturn("Replaced stagnant goal");
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(givenUpGoal))
                .thenReturn(List.of())
                .thenReturn(List.of());
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUpGoal);

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        when(goalCommands.sanitizeProposedSubGoals(anyList())).thenReturn(List.of("Fresh replacement"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-pruned")
                .lastEvolutionFingerprint("stale-fp")
                .lastEvaluatedEvolutionFingerprint("stale-eval-fp")
                .build();

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.lastEvolutionFingerprint()).isNull();
        assertThat(updated.lastEvaluatedEvolutionFingerprint()).isNull();
    }

    @Test
    void execute_whenBacklogNotEmpty_doesNotClearEvolutionFingerprints() {
        // T1-CH guard: fingerprints must be preserved when T1-CA does NOT fire
        // (backlog is non-empty → normal injection path, not root injection).

        GoalEntity activeGoal = org.mockito.Mockito.spy(new GoalEntity());
        when(activeGoal.getId()).thenReturn("sub-active");
        when(activeGoal.getDescription()).thenReturn("Active subgoal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of());
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(activeGoal));
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(activeGoal);

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn("root-1");
        when(root.getDescription()).thenReturn("Root");
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        { String spec = root.getDescription(); lenient().when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn(spec); }
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-active")
                .lastEvolutionFingerprint("live-fp")
                .lastEvaluatedEvolutionFingerprint("live-eval-fp")
                .build();

        CycleContextData updated = agent.execute(ctx);

        assertThat(updated.lastEvolutionFingerprint()).isEqualTo("live-fp");
        assertThat(updated.lastEvaluatedEvolutionFingerprint()).isEqualTo("live-eval-fp");
    }

    // T1-DC: processRemovals guard — refuse prune when an evolution this cycle has not yet
    // been evaluated (residual case; T1-DA's accepted-but-unmerged guard removed in T1-DC).

    @Test
    void processRemovals_refusesPruneWhenEvolutionUnevaluated() {
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity current = org.mockito.Mockito.spy(new GoalEntity());
        when(current.getStatus()).thenReturn(GoalStatus.ACTIVE);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(current);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(target));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        // evolution produced fp-new this cycle; evaluation has not yet caught up to it.
        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .lastEvolutionFingerprint("fp-new")
                .lastEvaluatedEvolutionFingerprint("fp-old")
                .build();

        agent.execute(ctx);

        verify(goalProgression, never()).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void processRemovals_allowsPruneWhenFingerprintsMatch() {
        // When fingerprints match, evaluation has caught up — pruning is safe even with
        // ACCEPTED + !merged because EvaluationAgent's ROLE_MERGE signal will run merge
        // before the planner is consulted (and merge gates on its own state).
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity givenUp = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUp.getStatus()).thenReturn(GoalStatus.GIVEN_UP);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUp);
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(target))
                .thenReturn(List.of());
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .lastEvolutionFingerprint("fp-same")
                .lastEvaluatedEvolutionFingerprint("fp-same")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .merged(false)
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void processRemovals_allowsPruneWhenNoEvolutionFingerprint() {
        // No evolution this cycle (planner-only or first-ever cycle): nothing to lose, allow prune.
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity givenUp = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUp.getStatus()).thenReturn(GoalStatus.GIVEN_UP);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUp);
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(target))
                .thenReturn(List.of());
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void processRemovals_allowsPruneWhenMutationStateRejected() {
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity givenUp = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUp.getStatus()).thenReturn(GoalStatus.GIVEN_UP);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUp);
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(target))
                .thenReturn(List.of());
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .mutationState(MutationAcceptanceState.REJECTED)
                .merged(false)
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void processRemovals_allowsPruneWhenAlreadyMerged() {
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity givenUp = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUp.getStatus()).thenReturn(GoalStatus.GIVEN_UP);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUp);
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(target))
                .thenReturn(List.of());
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .merged(true)
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void processRemovals_allowsPruneWhenEvolutionNoOp() {
        GoalEntity target = org.mockito.Mockito.spy(new GoalEntity());
        when(target.getId()).thenReturn("sub-target");
        when(target.getDescription()).thenReturn("Target goal");

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of("Target goal"));
        when(plannerHost.plan(any())).thenReturn(outcome);

        GoalEntity givenUp = org.mockito.Mockito.spy(new GoalEntity());
        when(givenUp.getStatus()).thenReturn(GoalStatus.GIVEN_UP);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(givenUp);
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(target))
                .thenReturn(List.of());
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-target")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .merged(false)
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.EVOLUTION_NOOP, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.1)));

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-target"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
    }

    @Test
    void execute_structuredReplan_injectsNewGoalsEvenWhenBacklogNonEmpty() {
        // Failing-run scenario: LLM removes one stuck goal AND proposes a prerequisite goal
        // (e.g. "Add Maven POM file") in the same response. Backlog goes from 2 → 1 after
        // removal — non-empty. Without the structured-replan branch the new goal is dropped
        // by the "skipping injection — N active subgoals already in backlog" guard.
        GoalEntity toRemove = org.mockito.Mockito.spy(new GoalEntity());
        when(toRemove.getId()).thenReturn("sub-stuck");
        when(toRemove.getDescription()).thenReturn("Stuck goal");

        GoalEntity sibling = org.mockito.Mockito.spy(new GoalEntity());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.updated()).thenReturn(true);
        when(outcome.goalsToRemove()).thenReturn(List.of("Stuck goal"));
        when(outcome.newGoals()).thenReturn(List.of("Add Maven POM file"));
        when(outcome.goalCriteria()).thenReturn(Map.of(
                "Add Maven POM file", List.of("Project root contains pom.xml")));
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalCommands.sanitizeProposedSubGoals(anyList()))
                .thenReturn(List.of("Add Maven POM file"));
        when(similarityService.snapshotKnownDescriptions()).thenReturn(List.of());
        when(similarityService.isDuplicate(anyString(), anyList())).thenReturn(false);

        GoalEntity activeAfterRemoval = org.mockito.Mockito.spy(new GoalEntity());
        when(activeAfterRemoval.getStatus()).thenReturn(GoalStatus.ACTIVE);
        when(goalPlannerService.getCurrentSubGoal()).thenReturn(activeAfterRemoval);

        // Before removal: 2 goals in backlog. After removal: 1 goal (still non-empty).
        when(goalPlannerService.getRemainingGoals())
                .thenReturn(List.of(toRemove, sibling))  // processRemovals match stream
                .thenReturn(List.of(sibling));            // post-removal count
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-stuck")
                .build();

        agent.execute(ctx);

        verify(goalProgression).transitionGoal(eq("sub-stuck"), eq(GoalStatus.SUBSUMED), anyString(), eq(SubsumptionReason.REPLACED));
        // The new goal must be injected at root level (parent=null) — same scope as the removed one.
        verify(goalCommands).addSubGoal(anyString(), eq("Add Maven POM file"), eq(true), atRoot(), eq("planner"), isNull());
    }

    @Test
    void execute_noRemovals_doesNotInjectWhenBacklogNonEmpty() {
        // Guard against regression: REPLAN_REQUESTED-driven pile-on (no removals) must still
        // be suppressed when the backlog is non-empty. Only paired removal+append unlocks it.
        GoalEntity existing = org.mockito.Mockito.spy(new GoalEntity());

        PlannerOutcome outcome = mock(PlannerOutcome.class);
        when(outcome.goalsToRemove()).thenReturn(List.of()); // no removals
        when(plannerHost.plan(any())).thenReturn(outcome);

        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(existing));
        when(goalPlannerService.getRootGoal()).thenReturn(null);
        when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());

        CycleContextData ctx = CycleContextData.builder()
                .currentGoalId("root-1")
                .currentSubGoalId("sub-existing")
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.0)));

        agent.execute(ctx);

        verify(goalCommands, never()).addSubGoal(anyString(), anyString(), anyBoolean(), atRoot(), eq("planner"), isNull());
    }


    /** The parent adoption gives a subgoal planned at the root: the root's id, or null when there is no root. */
    private static String atRoot() {
        return argThat(parent -> parent == null || parent.equals("root-1"));
    }

}