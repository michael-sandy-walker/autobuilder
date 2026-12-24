package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.engine.Continuation;
import com.walpro.autobuilder.core.service.CycleCoordinator;
import com.walpro.autobuilder.core.service.ProjectLifecycle;
import com.walpro.autobuilder.core.service.RecoveryCoordinator;
import com.walpro.autobuilder.core.service.RunCoordinator;

import java.util.concurrent.locks.ReentrantLock;

/**
 * The parts {@link RunBuilder} wired under a run coordinator, so a test reaches the one it tests -- a test starts a
 * cycle the way the application does, {@code run.tick()}, and can hold the run lock.
 */
public final class Run {

    private Run() {
    }

    /** T4-MC step 3: the project lifecycle the builder wired. */
    public static ProjectLifecycle lifecycleOf(RunCoordinator run) {
        return (ProjectLifecycle) field(run, "lifecycle");
    }

    /**
     * T4-EG: a Continue as the start does it -- the lifecycle restores the point, the run coordinator takes over what
     * was restored into the run's state.
     */
    public static void continueProject(RunCoordinator run) {
        Object continued = org.springframework.test.util.ReflectionTestUtils.invokeMethod(lifecycleOf(run), "continueProject");
        if (continued != null) org.springframework.test.util.ReflectionTestUtils.invokeMethod(run, "continuedFrom", continued);
    }

    /** How the strategy goes on, as the builder wired it, to set or read its streaks. */
    public static Continuation continuationOf(RunCoordinator run) {
        return (Continuation) field(run, "continuation");
    }

    /** T4-MC step 4: the recovery coordinator the builder wired. */
    public static RecoveryCoordinator recoveryOf(RunCoordinator run) {
        return (RecoveryCoordinator) field(run, "recovery");
    }

    /** T4-MC step 5c: the cycle coordinator the builder wired. */
    public static CycleCoordinator cycleOf(RunCoordinator run) {
        return (CycleCoordinator) field(run, "cycles");
    }

    /** The run lock, for a test that plays a cycle holding it. */
    public static ReentrantLock lockOf(RunCoordinator run) {
        return (ReentrantLock) field(run, "lock");
    }

    private static Object field(RunCoordinator run, String name) {
        try {
            java.lang.reflect.Field f = RunCoordinator.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(run);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
