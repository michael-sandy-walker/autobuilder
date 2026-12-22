package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.service.AutobuilderService;
import com.walpro.autobuilder.core.service.ProjectLifecycle;
import com.walpro.autobuilder.core.service.RunCoordinator;

import java.util.concurrent.locks.ReentrantLock;

/**
 * T4-MC step 2: the run coordinator of a service a test built ({@link AutobuilderServiceBuilder} wires a real one), so
 * a test starts a cycle the way the application does -- {@code Run.of(service).tick()} -- and can hold the run lock.
 */
public final class Run {

    private Run() {
    }

    public static RunCoordinator of(AutobuilderService service) {
        return (RunCoordinator) field(AutobuilderService.class, service, "run");
    }

    /** T4-MC step 3: the project lifecycle the builder wired to the service. */
    public static ProjectLifecycle lifecycleOf(AutobuilderService service) {
        return (ProjectLifecycle) field(AutobuilderService.class, service, "lifecycle");
    }

    /**
     * T4-EG: a Continue as the start does it -- the lifecycle restores the point, the service takes over what was
     * restored into the run's state.
     */
    public static void continueProject(AutobuilderService service) {
        Object continued = org.springframework.test.util.ReflectionTestUtils.invokeMethod(lifecycleOf(service), "continueProject");
        if (continued != null) org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "continuedFrom", continued);
    }

    /** T4-MC step 5a: the stop policy the builder wired to the service, to set or read its streaks. */
    public static com.walpro.autobuilder.core.engine.StopPolicy stopPolicyOf(AutobuilderService service) {
        return (com.walpro.autobuilder.core.engine.StopPolicy) field(AutobuilderService.class, service, "stopPolicy");
    }

    /** T4-MC step 4: the recovery coordinator the builder wired to the service. */
    public static com.walpro.autobuilder.core.service.RecoveryCoordinator recoveryOf(AutobuilderService service) {
        return (com.walpro.autobuilder.core.service.RecoveryCoordinator) field(AutobuilderService.class, service, "recovery");
    }

    /** T4-MC step 5c: the cycle coordinator the builder wired under the run coordinator. */
    public static com.walpro.autobuilder.core.service.CycleCoordinator cycleOf(AutobuilderService service) {
        return (com.walpro.autobuilder.core.service.CycleCoordinator) field(AutobuilderService.class, service, "cycles");
    }

    /** The run lock, for a test that plays a cycle holding it. */
    public static ReentrantLock lockOf(AutobuilderService service) {
        return (ReentrantLock) field(RunCoordinator.class, of(service), "lock");
    }

    static Object field(Class<?> owner, Object target, String name) {
        try {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
