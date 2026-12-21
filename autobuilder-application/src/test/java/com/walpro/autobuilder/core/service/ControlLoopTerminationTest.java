package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.testsupport.AutobuilderServiceBuilder;
import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.settings.AutobuilderConfigProperties;
import com.walpro.autobuilder.core.bootstrap.BuildSystemBootstrap;
import com.walpro.autobuilder.core.init.SystemResetConfig;
import com.walpro.autobuilder.core.lifecycle.CycleContextCoordinator;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.core.lifecycle.CycleExecutor;
import com.walpro.autobuilder.run.CycleResultState;
import com.walpro.autobuilder.core.lifecycle.SeedCoordinator;
import com.walpro.autobuilder.core.persistence.CyclePersistenceService;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.core.OrchestrationSnapshotService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Field;
import java.util.Optional;

import com.walpro.autobuilder.run.BasicSignals;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.platform.FileService;
@ExtendWith(MockitoExtension.class)
class ControlLoopTerminationTest {

    @Mock private SeedCoordinator seedCoordinator;
    @Mock private BuildSystemBootstrap buildSystemBootstrap;
    @Mock private FileService fileService;
    @Mock private AutobuilderConfigProperties autobuilderConfig;
    @Mock private SystemResetConfig systemResetConfig;
    @Mock private CycleContextCoordinator contextCoordinator;
    @Mock private CycleExecutor cycleExecutor;
    @Mock private CyclePersistenceService cyclePersistenceService;
    @Mock private CycleLoggingService cycleLoggingService;
    @Mock private GoalFixture goalPlannerService;
    @Mock private LlmCircuitBreaker llmCircuitBreaker;
    @Mock private com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker rootConvergenceTracker;
    @Mock private com.walpro.autobuilder.goal.GoalConsolidationService goalConsolidationService;

    private AutobuilderService newService() {
        return newService(java.util.function.UnaryOperator.identity());
    }

    /** The service with this test's mocks, plus what {@code extra} adds or replaces. */
    private AutobuilderService newService(java.util.function.UnaryOperator<AutobuilderServiceBuilder> extra) {
        AutobuilderService service = extra.apply(AutobuilderServiceBuilder.service()
                .with(SeedCoordinator.class, seedCoordinator)
                .with(BuildSystemBootstrap.class, buildSystemBootstrap)
                .with(FileService.class, fileService)
                .with(AutobuilderConfigProperties.class, autobuilderConfig)
                .with(SystemResetConfig.class, systemResetConfig)
                .with(CycleContextCoordinator.class, contextCoordinator)
                .with(CycleExecutor.class, cycleExecutor)
                .with(CyclePersistenceService.class, cyclePersistenceService)
                .with(CycleLoggingService.class, cycleLoggingService)
                .with(GoalFixture.class, goalPlannerService)
                .with(LlmCircuitBreaker.class, llmCircuitBreaker)
                .with(com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.class, rootConvergenceTracker)
                .with(com.walpro.autobuilder.goal.GoalConsolidationService.class, goalConsolidationService)
                .with(com.walpro.autobuilder.platform.RunIdentityService.class, org.mockito.Mockito.mock(com.walpro.autobuilder.platform.RunIdentityService.class))
                .with(com.walpro.autobuilder.adapter.KernelArtifactPublisher.class, org.mockito.Mockito.mock(com.walpro.autobuilder.adapter.KernelArtifactPublisher.class))
                .with(com.walpro.autobuilder.adapter.ProjectKernel.class, org.mockito.Mockito.mock(com.walpro.autobuilder.adapter.ProjectKernel.class)))
                .build();
        // The convergence brake is a pass-through unless a test exercises it explicitly.
        lenient().when(rootConvergenceTracker.track(any()))
                .thenAnswer(inv -> inv.getArgument(0));
        return service;
    }

    @Test
    void runAutobuilderCycle_whenLastCycleGoalFulfilled_shortCircuitsAndDoesNotPrepareOrExecute() throws Exception {
        AutobuilderService service = newService();

        CycleContextData fulfilled = CycleContextData.builder()
                .cycleName("cycle-fulfilled")
                .cycleResultState(CycleResultState.GOAL_FULFILLED)
                .build();

        setField(service, "context", fulfilled);

        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        // Hard invariant: no more work after goal fulfilled
        verifyNoInteractions(contextCoordinator, cycleExecutor, cyclePersistenceService, cycleLoggingService);

        // Context remains unchanged
        assertThat(service.getContext()).isPresent();
        assertThat(service.getContext().get().cycleName()).isEqualTo("cycle-fulfilled");
        assertThat(service.getContext().get().cycleResultState()).isEqualTo(CycleResultState.GOAL_FULFILLED);
    }

    @Test
    void runAutobuilderCycle_goalFulfilledPause_emitsSystemPausedOnceOnTheTransition() throws Exception {
        // T5-BF: the happy-path halt must leave a trace in the behaviour stream — exactly one
        // system_paused on the false→true transition, none on subsequent (already-paused) ticks.
        var behaviourLogger = mock(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        AutobuilderService service = newService(b -> b.with(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class, behaviourLogger));

        CycleContextData fulfilled = CycleContextData.builder()
                .cycleName("cycle-fulfilled")
                .cycleResultState(CycleResultState.GOAL_FULFILLED)
                .build();
        setField(service, "context", fulfilled);

        com.walpro.autobuilder.testsupport.Run.of(service).tick();
        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        verify(behaviourLogger, times(1)).systemPaused("cycle-fulfilled", "goal-fulfilled", 0);
    }

    @Test
    void runAutobuilderCycle_reasonPause_emitsSystemPausedOnceViaTheCatchAll() throws Exception {
        // T5-BF follow-up: pause paths that only record a pausedReason (empty-backlog injection
        // limit, runaway guards, user pause…) previously emitted NO behaviour event — the
        // 2026-07-16 afternoon halt was invisible to the cockpit. The skip-branch catch-all
        // emits exactly once per pause episode.
        var behaviourLogger = mock(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        AutobuilderService service = newService(b -> b.with(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class, behaviourLogger));

        CycleContextData paused = CycleContextData.builder()
                .cycleName("cycle-halted")
                .cycleResultState(CycleResultState.GOAL_EXHAUSTED)
                .build()
                .withPausedReason("empty-backlog-injection-limit");
        setField(service, "context", paused);

        com.walpro.autobuilder.testsupport.Run.of(service).tick();
        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        verify(behaviourLogger, times(1))
                .systemPaused("cycle-halted", "empty-backlog-injection-limit", 0);
        verifyNoInteractions(contextCoordinator, cycleExecutor);
    }

    @Test
    void runAutobuilderCycle_whenSchedulerDisabled_abortsBeforePrepareRuntimeContext() throws Exception {
        AutobuilderService service = newService();

        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);

        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        verifyNoInteractions(contextCoordinator, cycleExecutor, cyclePersistenceService, cycleLoggingService);
    }

    @Test
    void requestedCycle_whenSchedulerDisabled_stillRunsAndSaysSo() throws Exception {
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        CycleContextData prepared = CycleContextData.builder().cycleName("cycle-1").build();
        CycleContextData executed = CycleContextData.builder().cycleName("cycle-1").cycleResultState(CycleResultState.CONTINUE).build();
        when(contextCoordinator.prepareRuntimeContext(any())).thenReturn(Optional.of(prepared));
        when(cycleExecutor.runCycle(prepared)).thenReturn(executed);
        when(cyclePersistenceService.persistSnapshot(executed)).thenReturn(executed);

        assertThat(com.walpro.autobuilder.testsupport.Run.of(service).requestedCycle()).isTrue();

        verify(cycleExecutor).runCycle(prepared);
    }

    @Test
    void cycleBoundary_recoversTheJournalAndRepairsThePointerBeforeTheContextIsRead() throws Exception {
        var publisher = mock(com.walpro.autobuilder.adapter.KernelArtifactPublisher.class);
        var behaviourLogger = mock(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        AutobuilderService service = newService(b -> b
                .with(com.walpro.autobuilder.adapter.KernelArtifactPublisher.class, publisher)
                .with(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class, behaviourLogger));
        when(publisher.hasJournal()).thenReturn(true);
        when(goalPlannerService.repairCurrentSubGoalIfStale())
                .thenReturn(new com.walpro.autobuilder.goal.GoalCommands.SubGoalRepair("done-goal", "next-goal", "completed"));
        CycleContextData prepared = CycleContextData.builder().cycleName("cycle-7").build();
        when(contextCoordinator.prepareRuntimeContext(any())).thenReturn(Optional.of(prepared));
        when(cycleExecutor.runCycle(prepared)).thenReturn(prepared);
        when(cyclePersistenceService.persistSnapshot(prepared)).thenReturn(prepared);

        assertThat(com.walpro.autobuilder.testsupport.Run.of(service).requestedCycle()).isTrue();

        InOrder order = inOrder(publisher, com.walpro.autobuilder.testsupport.TreeSync.of(goalPlannerService), goalPlannerService,
                contextCoordinator, cycleExecutor);
        order.verify(publisher).recover();
        order.verify(com.walpro.autobuilder.testsupport.TreeSync.of(goalPlannerService)).importGoalsTheJournalLacks();
        order.verify(com.walpro.autobuilder.testsupport.TreeSync.of(goalPlannerService)).recoverJournalGoals();
        order.verify(goalPlannerService).repairCurrentSubGoalIfStale();
        order.verify(contextCoordinator).prepareRuntimeContext(any());
        order.verify(cycleExecutor).runCycle(prepared);
        verify(publisher, times(1)).recover();
        verify(behaviourLogger).currentSubgoalRepaired("cycle-7", "done-goal", "next-goal", "completed");
    }

    @Test
    void cycleBoundary_opensTheOptInJournalFromTheLiveRootOnce(@org.junit.jupiter.api.io.TempDir java.nio.file.Path project)
            throws Exception {
        var files = new FileService(project.toString(), new com.fasterxml.jackson.databind.ObjectMapper());
        var kernel = new com.walpro.autobuilder.adapter.ProjectKernel(files,
                new com.walpro.autobuilder.build.FileRoleClassifier(new com.walpro.autobuilder.build.BuildToolProbeProperties()),
                new com.walpro.autobuilder.platform.RunIdentityService(files, new com.fasterxml.jackson.databind.ObjectMapper()),
                new com.walpro.autobuilder.persistence.ProjectKernelStorage(project));
        AutobuilderService service = newService(b -> b.with(com.walpro.autobuilder.adapter.ProjectKernel.class, kernel));
        var root = new com.walpro.autobuilder.run.goal.GoalEntity("goal-root", "Root goal", "system",
                com.walpro.autobuilder.run.goal.GoalType.GOAL, null);
        when(goalPlannerService.getRootGoal()).thenReturn(root);
        when(com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService).specification()).thenReturn("Root goal");
        when(goalPlannerService.getAllGoals()).thenReturn(java.util.List.of(root));
        CycleContextData prepared = CycleContextData.builder().cycleName("cycle-1").build();
        when(contextCoordinator.prepareRuntimeContext(any())).thenReturn(Optional.of(prepared));
        when(cycleExecutor.runCycle(prepared)).thenReturn(prepared);
        when(cyclePersistenceService.persistSnapshot(prepared)).thenReturn(prepared);

        assertThat(com.walpro.autobuilder.testsupport.Run.of(service).requestedCycle()).isTrue();
        assertThat(com.walpro.autobuilder.testsupport.Run.of(service).requestedCycle()).isTrue();

        var entries = new com.walpro.autobuilder.persistence.FileEventJournal(
                project.resolve("meta/kernel/project-events.json")).readAfter(0, 10);
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0).payload()).isInstanceOfSatisfying(
                com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped.class, bootstrap -> {
                    assertThat(bootstrap.legacyRootGoalId()).isEqualTo("goal-root");
                    assertThat(bootstrap.rootGoal().specification().objective()).isEqualTo("Root goal");
                });
        assertThat(entries.get(1).payload()).isInstanceOf(com.walpro.autobuilder.kernel.event.LegacyStateImported.class);
    }

    @Test
    void releasingAHeldStart_waitsForTheRunLock() throws Exception {
        AutobuilderService service = newService();
        setField(com.walpro.autobuilder.testsupport.Run.lifecycleOf(service), "startRefused", true);
        var lock = com.walpro.autobuilder.testsupport.Run.lockOf(service);
        lock.lock();
        Thread release;
        try {
            release = new Thread(() -> {
                try {
                    service.startNow(com.walpro.autobuilder.core.init.StartMode.CONTINUE_LINEAGE);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            release.start();
            long deadline = System.currentTimeMillis() + 5_000;
            while (!lock.hasQueuedThread(release) && System.currentTimeMillis() < deadline) Thread.sleep(5);

            assertThat(lock.hasQueuedThread(release)).as("startNow queues on the run lock").isTrue();
        } finally {
            lock.unlock();
        }
        release.join(5_000);
        assertThat(release.isAlive()).isFalse();
    }

    @Test
    void requestedCycle_whenTheStartIsHeld_doesNotRunAndSaysSo() throws Exception {
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        setField(com.walpro.autobuilder.testsupport.Run.lifecycleOf(service), "startRefused", true);

        assertThat(com.walpro.autobuilder.testsupport.Run.of(service).requestedCycle()).isFalse();

        verifyNoInteractions(contextCoordinator, cycleExecutor);
    }

    @Test
    void runAutobuilderCycle_whenPrepareRuntimeContextEmpty_abortsAndDoesNotExecute() throws Exception {
        AutobuilderService service = newService();


        // prepare fails
        when(contextCoordinator.prepareRuntimeContext(any())).thenReturn(Optional.empty());

        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        verify(contextCoordinator).prepareRuntimeContext(any());
        verifyNoInteractions(cycleExecutor, cyclePersistenceService, cycleLoggingService);
    }

    @Test
    void runAutobuilderCycle_happyPath_callsPrepareThenExecuteThenPersistThenLogThenIngest_inThatOrder() throws Exception {
        AutobuilderService service = newService();


        CycleContextData prepared = CycleContextData.builder().cycleName("cycle-1").build();
        CycleContextData executed = CycleContextData.builder().cycleName("cycle-1").cycleResultState(CycleResultState.CONTINUE).build();
        CycleContextData persisted = CycleContextData.builder().cycleName("cycle-1").cycleResultState(CycleResultState.CONTINUE).build();

        when(contextCoordinator.prepareRuntimeContext(any())).thenReturn(Optional.of(prepared));
        when(cycleExecutor.runCycle(prepared)).thenReturn(executed);
        when(cyclePersistenceService.persistSnapshot(executed)).thenReturn(persisted);

        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        InOrder inOrder = inOrder(contextCoordinator, cycleExecutor, cyclePersistenceService, cycleLoggingService);
        inOrder.verify(contextCoordinator).prepareRuntimeContext(any());
        inOrder.verify(cycleExecutor).runCycle(prepared);
        inOrder.verify(cyclePersistenceService).persistSnapshot(executed);
        inOrder.verify(cycleLoggingService).logCycleSummary(persisted);

        assertThat(service.getContext()).isPresent();
        assertThat(service.getContext().get()).isSameAs(persisted);
    }

    @Test
    void runAutobuilderCycle_whenLlmCircuitOpen_pausesAndSkipsCycle() throws Exception {
        AutobuilderService service = newService();

        when(llmCircuitBreaker.isOpen()).thenReturn(true);
        when(llmCircuitBreaker.pauseReason()).thenReturn("insufficient_quota");

        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        verifyNoInteractions(contextCoordinator, cycleExecutor, cyclePersistenceService, cycleLoggingService);

        assertThat(service.getContext()).isPresent();
        assertThat(com.walpro.autobuilder.run.DerivedFacts.systemPaused(service.getContext().get())).isTrue();
    }

    @Test
    void pause_whenSchedulerDisabledAndNoCycleEverRan_haltsAtOnce() throws Exception {
        // T1-GO: no tick turns the recorded pause into a halt when the scheduler is off, so the stop
        // from the home screen never ended the run.
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        service.pause("user-pause");
        // The tick still fires with the scheduler off; it must not clear the halt (seen live 2026-11-16).
        com.walpro.autobuilder.testsupport.Run.of(service).tick();

        assertThat(service.haltReason()).contains("user-pause");
        assertThat(service.isPaused()).isTrue();
        verifyNoInteractions(contextCoordinator, cycleExecutor);
    }

    @Test
    void pause_whenSchedulerDisabledWithAContext_recordsTheReasonAndHalts() throws Exception {
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        setField(service, "context", CycleContextData.builder().cycleName("cycle-1")
                .cycleResultState(CycleResultState.CONTINUE).build());

        service.pause(null);

        assertThat(service.haltReason()).contains("user-pause");
        assertThat(service.getContext().get().pausedReason()).isEqualTo("user-pause");
    }

    @Test
    void pause_whenSchedulerDisabled_waitsForACycleUnderWay() throws Exception {
        // A cycle started by hand holds the lock; the stop must not end the run from under it.
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        java.util.concurrent.CountDownLatch inCycle = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread cycle = new Thread(() -> com.walpro.autobuilder.testsupport.Run.of(service).exclusively(() -> {
            inCycle.countDown();
            try {
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        cycle.start();
        assertThat(inCycle.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        // T4-ML: the stop answers at once (it used to wait out the cycle) and halts the run when the cycle ends.
        assertThat(service.pause("user-pause")).as("applied when the cycle ends, not now").isFalse();
        assertThat(service.haltReason()).isEmpty();
        release.countDown();
        cycle.join(5000);
        assertThat(service.haltReason()).contains("user-pause");
    }

    @Test
    void pause_whenSchedulerEnabled_leavesTheHaltToTheTick() throws Exception {
        AutobuilderService service = newService();
        setField(service, "context", CycleContextData.builder().cycleName("cycle-1")
                .cycleResultState(CycleResultState.CONTINUE).build());

        service.pause("user-pause");

        assertThat(service.haltReason()).isEmpty();
        assertThat(service.getContext().get().pausedReason()).isEqualTo("user-pause");
    }

    @Test
    void clearHaltSignals_liftsAHaltTakenWithoutTheScheduler() throws Exception {
        AutobuilderService service = newService();
        com.walpro.autobuilder.testsupport.Settings.replace(service, v -> v.schedulerEnabled = false);
        service.pause("user-pause");

        service.clearHaltSignals();

        assertThat(service.haltReason()).isEmpty();
        assertThat(service.isPaused()).isFalse();
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }
}