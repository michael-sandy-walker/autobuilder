package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.coldread.ReverseEngineeringJob;
import com.walpro.autobuilder.testsupport.RunBuilder;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.testsupport.Run;
import com.walpro.autobuilder.testsupport.Settings;
/**
 * T4-ML: operator commands share the run lock. A change made between cycles waits for the cycle under way and gets
 * the lock before the next tick, or is refused with nothing applied; a pause or a signal never waits, and is applied at
 * once or when the cycle ends.
 */
class RunCommandTest {

    /** T4-MD step 8: the goal writes, mocked as the planner is. */
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands =
            org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalCommands.class);

    private final ReverseEngineeringJob reverseEngineering = mock(ReverseEngineeringJob.class);
    private RunCoordinator service;
    private ReentrantLock lock;
    private GoalFixture goals;
    private FileService files;

    @BeforeEach
    void setUp() {
        goals = mock(GoalFixture.class);
        files = mock(FileService.class);
        service = RunBuilder.run()
                .with(GoalFixture.class, goals)
                .with(com.walpro.autobuilder.goal.GoalCommands.class, goalCommands)
                .with(FileService.class, files)
                .with(ReverseEngineeringJob.class, reverseEngineering)
                .build();
        lock = Run.lockOf(service);
    }

    @Test
    @DisplayName("no goal is set while the project is being reverse-engineered, which gives it one")
    void noGoalWhileTheProjectIsBeingReverseEngineered() {
        when(reverseEngineering.working()).thenReturn(true);

        assertThatThrownBy(() -> service.setRootGoal("Keep a ledger"))
                .isInstanceOf(RunCoordinator.BeingReverseEngineered.class);
        org.mockito.Mockito.verifyNoInteractions(goalCommands);
    }

    @Test
    @DisplayName("a command waiting on a cycle gets the lock at its end, before the next tick takes it again")
    void aWaitingCommandGoesBeforeTheNextTick() throws Exception {
        // The fast profile's ticks follow each other within a millisecond; with an unfair lock the next tick took it
        // again first and a waiting command never got in (2026-11-08).
        List<String> order = new CopyOnWriteArrayList<>();
        lock.lock();   // a cycle under way
        Thread command = new Thread(() -> service.exclusively(() -> order.add("command")));
        command.start();
        while (!lock.hasQueuedThread(command)) Thread.onSpinWait();

        lock.unlock();   // the cycle ends ...
        lock.lock();     // ... and the next tick asks at once
        order.add("tick");
        lock.unlock();
        command.join(5_000);

        assertThat(order).containsExactly("command", "tick");
    }

    @Test
    @DisplayName("a command the cycle outlasts is refused, and nothing of it is applied")
    void aCommandTheCycleOutlastsIsRefused() throws Exception {
        Settings.replace(service, v -> v.commandWaitSeconds = 1);
        holdTheLockInAnotherThread();

        assertThatThrownBy(() -> service.setRootGoal("Keep a ledger"))
                .isInstanceOf(RunCoordinator.CycleStillRunning.class)
                .hasMessageContaining("nothing was applied");
        verify(goalCommands, never()).addInitialGoal(anyString(), anyString(), anyString());
        verify(files, never()).writeFile(anyString(), anyString());
    }

    @Test
    @DisplayName("a pause during a cycle answers at once and is applied when the cycle ends")
    void aPauseDuringACycleIsAppliedAtItsEnd() throws Exception {
        ReflectionTestUtils.setField(service, "context", CycleContextData.builder().cycleName("cycle-1").build());
        CountDownLatch end = new CountDownLatch(1);
        Thread cycle = new Thread(() -> service.exclusively(() -> {   // holds the run lock like a cycle
            try {
                end.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        cycle.start();
        while (!lock.isLocked()) Thread.onSpinWait();

        assertThat(service.pause("user-pause")).as("queued, not applied").isFalse();
        assertThat(service.getContext().orElseThrow().pausedReason()).isNull();

        end.countDown();
        cycle.join(5_000);
        assertThat(service.getContext().orElseThrow().pausedReason()).isEqualTo("user-pause");
    }

    @Test
    @DisplayName("a pause with no cycle under way is applied at once")
    void aPauseBetweenCyclesIsAppliedAtOnce() {
        ReflectionTestUtils.setField(service, "context", CycleContextData.builder().cycleName("cycle-1").build());

        assertThat(service.pause("user-pause")).isTrue();
        assertThat(service.getContext().orElseThrow().pausedReason()).isEqualTo("user-pause");
    }

    @Test
    @DisplayName("the root goal is set once: written as given, the loop released; a second one is refused")
    void theRootGoalIsSetOnce() throws Exception {
        ReflectionTestUtils.setField(Run.lifecycleOf(service), "awaitingGoal", true);
        when(goals.getRootGoal()).thenReturn(null);

        String id = service.setRootGoal("  Keep a ledger\n");

        verify(files).writeFile("bootstrap/seed.txt", "  Keep a ledger\n");
        verify(goalCommands).addInitialGoal(eq(id), eq("  Keep a ledger\n"), eq("operator"));
        assertThat(Run.lifecycleOf(service).awaitingGoal()).isFalse();

        GoalEntity root = org.mockito.Mockito.spy(new GoalEntity());
        when(root.getId()).thenReturn(id);
        when(goals.getRootGoal()).thenReturn(root);
        assertThatThrownBy(() -> service.setRootGoal("Something else"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(id);
        verify(goalCommands).addInitialGoal(anyString(), any(), any());
    }

    private void holdTheLockInAnotherThread() throws InterruptedException {
        CountDownLatch held = new CountDownLatch(1);
        Thread cycle = new Thread(() -> {
            lock.lock();
            held.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        });
        cycle.setDaemon(true);
        cycle.start();
        held.await();
    }
}
