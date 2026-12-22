package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.service.AutobuilderService;
import com.walpro.autobuilder.core.service.RunSettings;
import com.walpro.autobuilder.core.service.RunCoordinator;

import java.util.function.Consumer;

/**
 * T4-MC step 1: run settings for a test -- the application's defaults with what the test changes.
 *
 * <pre>{@code
 * RunSettings s = Settings.of(v -> v.preserveIntervalCycles = 3);
 * Settings.replace(service, v -> v.schedulerEnabled = false);
 * }</pre>
 */
public final class Settings {

    private Settings() {
    }

    /** The settings' values, defaulted as {@link RunSettings}'s annotations default them. */
    public static final class Values {
        public boolean schedulerEnabled = true;
        public boolean bootstrapEnabled = true;
        public int preserveIntervalCycles = 10;
        public int maxSubgoalExhaustions = 5;
        public int minExhaustedChildren = 5;
        public int zeroWorkLimit = 5;
        public int plannerEmptyOutputLimit = 5;
        public long commandWaitSeconds = 90;

        private static Values from(RunSettings s) {
            Values v = new Values();
            v.schedulerEnabled = s.schedulerEnabled();
            v.bootstrapEnabled = s.bootstrapEnabled();
            v.preserveIntervalCycles = s.preserveIntervalCycles();
            v.maxSubgoalExhaustions = s.maxSubgoalExhaustions();
            v.minExhaustedChildren = s.minExhaustedChildren();
            v.zeroWorkLimit = s.zeroWorkLimit();
            v.plannerEmptyOutputLimit = s.plannerEmptyOutputLimit();
            v.commandWaitSeconds = s.commandWaitSeconds();
            return v;
        }

        private RunSettings settings() {
            return new RunSettings(schedulerEnabled, bootstrapEnabled, preserveIntervalCycles, maxSubgoalExhaustions,
                    minExhaustedChildren, zeroWorkLimit, plannerEmptyOutputLimit, commandWaitSeconds);
        }
    }

    public static RunSettings defaults() {
        return new Values().settings();
    }

    public static RunSettings of(Consumer<Values> change) {
        Values v = new Values();
        change.accept(v);
        return v.settings();
    }

    private static void set(Class<?> owner, Object target, RunSettings settings) throws ReflectiveOperationException {
        java.lang.reflect.Field field = owner.getDeclaredField("settings");
        field.setAccessible(true);
        field.set(target, settings);
    }

    /** Changes the settings of a service already built -- for a test that changes one between two steps. */
    public static void replace(AutobuilderService service, Consumer<Values> change) {
        try {
            RunCoordinator run = Run.of(service);
            java.lang.reflect.Field field = RunCoordinator.class.getDeclaredField("settings");
            field.setAccessible(true);
            Values v = Values.from((RunSettings) field.get(run));
            change.accept(v);
            RunSettings replaced = v.settings();
            // every part the builder wired reads the same settings
            set(RunCoordinator.class, run, replaced);
            set(com.walpro.autobuilder.core.service.CycleCoordinator.class, Run.cycleOf(service), replaced);
            set(com.walpro.autobuilder.core.engine.StopPolicy.class, Run.stopPolicyOf(service), replaced);
            set(com.walpro.autobuilder.core.service.RecoveryCoordinator.class, Run.recoveryOf(service), replaced);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
