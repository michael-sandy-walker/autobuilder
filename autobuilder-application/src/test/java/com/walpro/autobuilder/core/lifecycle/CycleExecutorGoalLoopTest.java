package com.walpro.autobuilder.core.lifecycle;

import com.walpro.autobuilder.testsupport.SignalAgings;
import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.analysis.heuristic.SubGoalFulfillmentHeuristic;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.analysis.pattern.EmptyDiffDetector;
import com.walpro.autobuilder.analysis.pattern.ScopeThrashSignalAnalyzer;
import com.walpro.autobuilder.analysis.problem.GoalCompletionDecider;
import com.walpro.autobuilder.analysis.scope.SubgoalScopeGuard;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.core.engine.ExecutionEngine;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.interpretation.InterpretationService;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.AttemptIds;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.goal.PlanningCallback;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.CycleEndedEvent;
/**
 * Goal-loop regression test:
 * When the current leaf is fulfilled and the branch is exhausted, the GoalFixture callback may inject new leaves.
 * CycleExecutor should end the cycle pointing at the newly injected leaf (not "stuck" at null / old scope).
 */
@ExtendWith(MockitoExtension.class)
class CycleExecutorGoalLoopTest {

    @TempDir
    Path tempDir;

    private ExecutionEngine adaptiveExecutionEngine;
    private SubGoalFulfillmentHeuristic subGoalFulfillmentHeuristic;
    private InterpretationService interpretationService;
    private CycleScoreRecorder cycleScoreRecorder;
    private GoalCompletionDecider goalCompletionDecider;
    private EmptyDiffDetector emptyDiffDetector;
    private ScopeThrashSignalAnalyzer scopeThrashSignalAnalyzer;
    private SubgoalScopeGuard subgoalScopeGuard;

    private FileService fileService;
    private GoalGraphService goalGraphService;
    private GoalPlannerConfigProperties goalPlannerConfig;

    private GoalFixture goalPlannerService; // real (or spy)
    private CycleExecutor cycleExecutor;

    @BeforeEach
    void setUp() throws IOException {
        adaptiveExecutionEngine = mock(ExecutionEngine.class);
        subGoalFulfillmentHeuristic = mock(SubGoalFulfillmentHeuristic.class);
        interpretationService = mock(InterpretationService.class);
        cycleScoreRecorder = mock(CycleScoreRecorder.class);
        goalCompletionDecider = mock(GoalCompletionDecider.class);
        emptyDiffDetector = mock(EmptyDiffDetector.class);
        scopeThrashSignalAnalyzer = mock(ScopeThrashSignalAnalyzer.class);
        subgoalScopeGuard = mock(SubgoalScopeGuard.class);

        fileService = mock(FileService.class);
        goalGraphService = mock(GoalGraphService.class);
        goalPlannerConfig = mock(GoalPlannerConfigProperties.class);

        when(goalPlannerConfig.isMigrateToGraph()).thenReturn(false);

        Path goalFile = tempDir.resolve("GoalStack.json");
        when(fileService.resolveSecurePath("meta/GoalStack.json")).thenReturn(goalFile);
        when(fileService.existsResolved(goalFile)).thenReturn(false);

        // real service, but spy so we can keep attempt-ids deterministic
        goalPlannerService = PlannerJournals.spiedPlanner(fileService, goalGraphService, goalPlannerConfig);
        goalPlannerService.setCurrentCycleContext(CycleContextData.builder().build());
        com.walpro.autobuilder.testsupport.TreeSync.of(goalPlannerService).load();

        var commandsSpy = com.walpro.autobuilder.testsupport.Commands.spied(goalPlannerService);
        doReturn(new AttemptIds("attempt-1", "attempt-parent-0"))
                .when(commandsSpy).ensureAttemptIdsForCurrentScope();

        doAnswer(inv -> new AttemptIds("attempt-x", "attempt-y"))
                .when(commandsSpy).ensureAttemptIdsFor(anyString());

        MutationSnapshotService mutationSnapshotService = mock(MutationSnapshotService.class);

        cycleExecutor = new CycleExecutor(
                adaptiveExecutionEngine,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.workItems(goalPlannerService), com.walpro.autobuilder.testsupport.Tree.requirements(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService), com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService),
                subGoalFulfillmentHeuristic,
                interpretationService,
                cycleScoreRecorder,
                goalCompletionDecider,
                emptyDiffDetector,
                scopeThrashSignalAnalyzer,
                subgoalScopeGuard);
        org.springframework.test.util.ReflectionTestUtils.setField(cycleExecutor, "kernelPublisher", org.mockito.Mockito.mock(com.walpro.autobuilder.adapter.KernelArtifactPublisher.class));

        // identity-ish pipeline: keep CycleExecutor in control
        SignalAgings.endCyclesOf(adaptiveExecutionEngine, SignalAgings.plain());
        when(adaptiveExecutionEngine.runCycle(any()))
                .thenAnswer(inv -> inv.getArgument(0, CycleContextData.class));
        when(emptyDiffDetector.detect(any()))
                .thenAnswer(inv -> inv.getArgument(0, CycleContextData.class));
        when(scopeThrashSignalAnalyzer.analyze(any()))
                .thenAnswer(inv -> inv.getArgument(0, CycleContextData.class));
        when(interpretationService.interpret(any()))
                .thenAnswer(inv -> inv.getArgument(0, CycleContextData.class));
        when(goalCompletionDecider.decide(any(), anyBoolean()))
                .thenReturn(mock(GoalCompletionDecider.CompletionDecision.class));
        when(subgoalScopeGuard.guard(any(CycleContextData.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    /** T4-MN: the cycle tells the live goal view it ended through an event, with the context it ended with. */
    @Test
    void theEndOfACycleIsPublishedAsAnEvent() {
        Commands.of(goalPlannerService).resetInitialGoal("root", "Root");
        Commands.of(goalPlannerService).addSubGoal("g1", "Only leaf", true, "root");
        Commands.of(goalPlannerService).setAcceptanceCriteria("g1", List.of("done"));
        Commands.of(goalPlannerService).saveCriteriaPassStatus("g1", java.util.Map.of(1, true));
        when(subGoalFulfillmentHeuristic.decide(any()))
                .thenReturn(SubGoalFulfillmentHeuristic.FulfillmentDecision.yes(0.95, "ok"));
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        cycleExecutor.setEvents(events);

        CycleContextData out = cycleExecutor.runCycle(CycleContextData.builder().cycleName("cycle-1")
                .remainingGoals(List.of()).completedGoals(List.of()).build());

        var published = org.mockito.ArgumentCaptor.forClass(Object.class);
        org.mockito.Mockito.verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(published.capture());
        assertThat(published.getAllValues()).filteredOn(CycleEndedEvent.class::isInstance).singleElement()
                .satisfies(e -> assertThat(((CycleEndedEvent) e).context().cycleName()).isEqualTo(out.cycleName()));
    }

    /** The planner made another subgoal current after the proposal: the proposal's own is reviewed and closed. */
    @Test
    void whatAProposalAchievedBelongsToTheSubgoalItNames_notToTheOneMadeCurrentSince() {
        Commands.of(goalPlannerService).resetInitialGoal("root", "Root");
        Commands.of(goalPlannerService).addSubGoal("made-for", "Store ink", true, "root");
        Commands.of(goalPlannerService).setAcceptanceCriteria("made-for", List.of("done"));
        Commands.of(goalPlannerService).saveCriteriaPassStatus("made-for", java.util.Map.of(1, true));
        when(adaptiveExecutionEngine.runCycle(any())).thenAnswer(inv -> {
            Commands.of(goalPlannerService).addSubGoal("just-added", "Pour ink", true, "root");
            return inv.getArgument(0, CycleContextData.class).withCurrentSubGoalId("just-added").withProposalSubGoalId("made-for");
        });
        when(subGoalFulfillmentHeuristic.decide(any()))
                .thenReturn(SubGoalFulfillmentHeuristic.FulfillmentDecision.yes(0.95, "ok"));

        cycleExecutor.runCycle(CycleContextData.builder().cycleName("cycle-1").remainingGoals(List.of())
                .completedGoals(List.of()).build());

        var reviewed = org.mockito.ArgumentCaptor.forClass(CycleContextData.class);
        org.mockito.Mockito.verify(subgoalScopeGuard).guard(reviewed.capture());
        assertThat(reviewed.getValue().currentSubGoalId()).isEqualTo("made-for");
        assertThat(goalPlannerService.getGoalById("made-for").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(goalPlannerService.getGoalById("just-added").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(goalPlannerService.getCurrentSubGoal().getId()).isEqualTo("just-added");
    }

    @Test
    void runCycle_T1DH_whenLeafFulfilledAndFirstWaveSatisfied_skipsPlannerAndCompletesRoot() {
        // T1-DH: when fulfilling the last leaf would otherwise trigger a re-plan against root,
        // the pre-plan auto-complete check fires first. With ratio 1/1 = 1.0 > 0.5 the root is
        // marked COMPLETED and the planner callback is NOT invoked — preventing the cycle-7
        // duplicate-injection waste described in the T1-DH ticket.
        Commands.of(goalPlannerService).resetInitialGoal("root", "Root");
        Commands.of(goalPlannerService).addSubGoal("g1", "Only leaf", true, "root");
        // T2-DR: closure consults the observation ledger; seed banked criteria so g1 satisfies it.
        Commands.of(goalPlannerService).setAcceptanceCriteria("g1", List.of("done"));
        Commands.of(goalPlannerService).saveCriteriaPassStatus("g1", java.util.Map.of(1, true));

        assertThat(goalPlannerService.getCurrentSubGoal()).isNotNull();
        assertThat(goalPlannerService.getCurrentSubGoal().getId()).isEqualTo("g1");

        // planning callback would inject new leaves if invoked — assert it is not invoked.
        boolean[] callbackInvoked = {false};
        PlanningCallback callback = (ctx, parentId) -> {
            callbackInvoked[0] = true;
            Commands.of(goalPlannerService).addSubGoal("n1", "New 1", true, parentId);
            return 1;
        };
        com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService).setPlanningCallback(callback);

        when(subGoalFulfillmentHeuristic.decide(any()))
                .thenReturn(SubGoalFulfillmentHeuristic.FulfillmentDecision.yes(0.95, "ok"));

        CycleContextData in = CycleContextData.builder()
                .cycleName("cycle-1")
                
                .remainingGoals(List.of())
                .completedGoals(List.of())
                .build();

        CycleContextData out = cycleExecutor.runCycle(in);

        assertThat(callbackInvoked[0]).isFalse();
        assertThat(goalPlannerService.getCurrentSubGoal()).isNull();
        assertThat(goalPlannerService.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(out.currentGoalId()).isEqualTo("root");
        assertThat(goalPlannerService.getGoalById("n1")).isNull();
    }

    @Test
    void runCycle_T1DH_supersedesT1BKZeroInjectionPath_byPreemptingPlannerEntirely() {
        // T1-BK previously required REPLAN_REQUESTED and root=ACTIVE when the planner injected 0.
        // T1-DH supersedes that path for the single-child-completed configuration: the pre-plan
        // auto-complete check fires before the callback is reached, so root is marked COMPLETED
        // and the T1-BK fallback never runs (planInto returning 0 becomes structurally unreachable
        // from this entrypoint).
        Commands.of(goalPlannerService).resetInitialGoal("root", "Root");
        Commands.of(goalPlannerService).addSubGoal("g1", "Only leaf", true, "root");
        // T2-DR: closure consults the observation ledger; seed banked criteria so g1 satisfies it.
        Commands.of(goalPlannerService).setAcceptanceCriteria("g1", List.of("done"));
        Commands.of(goalPlannerService).saveCriteriaPassStatus("g1", java.util.Map.of(1, true));

        PlanningCallback callback = (ctx, parentId) -> 0;
        com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService).setPlanningCallback(callback);

        when(subGoalFulfillmentHeuristic.decide(any()))
                .thenReturn(SubGoalFulfillmentHeuristic.FulfillmentDecision.yes(0.95, "ok"));

        CycleContextData in = CycleContextData.builder()
                .cycleName("cycle-1")
                
                .remainingGoals(List.of())
                .completedGoals(List.of())
                .build();

        CycleContextData out = cycleExecutor.runCycle(in);

        assertThat(out.currentSubGoalId()).isNull();
        assertThat(out.currentGoalId()).isEqualTo("root");
        assertThat(goalPlannerService.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(goalPlannerService.getCurrentCycleContext().hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isFalse();
    }
}