package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.service.AutobuilderService;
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
