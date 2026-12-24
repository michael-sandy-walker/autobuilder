package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.engine.AdaptiveContinuation;
import com.walpro.autobuilder.core.engine.Continuation;
import com.walpro.autobuilder.core.service.RunCoordinator;
import com.walpro.autobuilder.core.service.ProjectLifecycle;
import com.walpro.autobuilder.core.service.RecoveryCoordinator;
import com.walpro.autobuilder.core.service.CycleCoordinator;
import com.walpro.autobuilder.core.service.RunSettings;
import com.walpro.autobuilder.core.service.StopPolicy;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds a run -- {@link RunCoordinator} over a real {@link CycleCoordinator}, {@link RecoveryCoordinator},
 * {@link StopPolicy} and {@link ProjectLifecycle} -- from the collaborators a test names; every other one is an inert
 * Mockito mock (every collaborator is required, as in the application) -- the tuning store a real one with nothing set,
 * and the goal progression and commands the ones of the test's planner when that planner is real. Each constructor takes
 * each collaborator once and each of a different type, so a collaborator is matched to its parameter by type -- a test
 * never counts positions; a type more than one of them takes is one instance shared by all.
 *
 * <pre>{@code
 * RunCoordinator run = RunBuilder.run()
 *         .with(RewindService.class, rewinds)
 *         .with(FileService.class, files)
 *         .build();
 * }</pre>
 */
public final class RunBuilder {

    private final Map<Class<?>, Object> given = new HashMap<>();

    private RunBuilder() {
    }

    public static RunBuilder run() {
        return new RunBuilder();
    }

    public <T> RunBuilder with(Class<T> type, T collaborator) {
        given.put(type, collaborator);
        return this;
    }

    /** Every field of {@code test} whose type is a constructor parameter -- the test's {@code @Mock}s, typically. */
    public RunBuilder withFieldsOf(Object test) {
        java.util.Set<Class<?>> parameters = new java.util.HashSet<>(java.util.List.of(constructorOf(ProjectLifecycle.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(StopPolicy.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(RecoveryCoordinator.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(CycleCoordinator.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(RunCoordinator.class).getParameterTypes()));
        for (java.lang.reflect.Field field : test.getClass().getDeclaredFields()) {
            if (!parameters.contains(field.getType())
                    && field.getType() != com.walpro.autobuilder.goal.GoalFixture.class) continue;
            field.setAccessible(true);
            try {
                given.put(field.getType(), field.get(test));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        return this;
    }

    public RunCoordinator build() {
        Map<Class<?>, Object> unused = new HashMap<>(given);
        // The goal package's owners over the fixture: its own when it is real, ones answering as it was stubbed when
        // it is a mock (see Owners); each only where the test gave none of that type.
        Object planner = given.remove(com.walpro.autobuilder.goal.GoalFixture.class);
        unused.remove(com.walpro.autobuilder.goal.GoalFixture.class);
        if (planner != null) {
            var goals = (com.walpro.autobuilder.goal.GoalFixture) planner;
            given.putIfAbsent(com.walpro.autobuilder.goal.GoalTree.class, Tree.of(goals));
            given.putIfAbsent(com.walpro.autobuilder.goal.GoalCommands.class, Commands.of(goals));
            given.putIfAbsent(com.walpro.autobuilder.goal.GoalProgression.class, Progression.of(goals));
            given.putIfAbsent(com.walpro.autobuilder.goal.GoalTreeSync.class, TreeSync.of(goals));
            given.putIfAbsent(com.walpro.autobuilder.goal.WorkItemIntake.class, Tree.workItems(goals));
            given.putIfAbsent(com.walpro.autobuilder.goal.purpose.PurposeService.class, Purpose.of(goals));
        }
        given.putIfAbsent(RunSettings.class, Settings.defaults());
        // T4-MC step 3: a real project lifecycle from the same collaborators (a test names each once, for whichever of
        // the two takes it), unless the test gave one.
        if (!given.containsKey(ProjectLifecycle.class)) {
            given.put(ProjectLifecycle.class,
                    construct(constructorOf(ProjectLifecycle.class), unused));
        }
        // the default strategy's own judgement of going on, unless the test gave one
        given.computeIfAbsent(Continuation.class, type -> new AdaptiveContinuation((RunSettings) given.get(RunSettings.class)));
        // T4-MC step 5a: a real stop policy from the same collaborators, unless the test gave one.
        if (!given.containsKey(StopPolicy.class)) {
            given.put(StopPolicy.class, construct(constructorOf(StopPolicy.class), unused));
        }
        // T4-MC step 4: a real recovery coordinator from the same collaborators (the lifecycle and stop policy above
        // among them), unless the test gave one.
        if (!given.containsKey(RecoveryCoordinator.class)) {
            given.put(RecoveryCoordinator.class, construct(constructorOf(RecoveryCoordinator.class), unused));
        }
        // T4-MC step 5c: a real cycle coordinator from the same collaborators, unless the test gave one.
        if (!given.containsKey(CycleCoordinator.class)) {
            given.put(CycleCoordinator.class, construct(constructorOf(CycleCoordinator.class), unused));
        }
        // T4-MC step 2: a real run coordinator over that cycle, from the same collaborators, unless the test gave one.
        if (!given.containsKey(RunCoordinator.class)) {
            given.put(RunCoordinator.class, construct(constructorOf(RunCoordinator.class), unused));
        }
        if (!unused.isEmpty()) throw new IllegalArgumentException(
                "not a constructor parameter of RunCoordinator, CycleCoordinator, RecoveryCoordinator, StopPolicy or ProjectLifecycle: "
                        + unused.keySet());
        return (RunCoordinator) given.get(RunCoordinator.class);
    }

    /**
     * An inert mock, except the tuning store: unset, it answers each parameter's code default, as in the application.
     */
    private static Object standIn(Class<?> type) {
        if (type == com.walpro.autobuilder.platform.TuningParameterStore.class) {
            return new com.walpro.autobuilder.platform.TuningParameterStore(new org.springframework.mock.env.MockEnvironment());
        }
        return org.mockito.Mockito.mock(type);
    }

    /**
     * Builds {@code type} through its one public constructor from the given collaborators, else stand-ins -- one per
     * type, shared by everything built after, as the application's beans are.
     */
    private Object construct(Constructor<?> constructor, Map<Class<?>, Object> unused) {
        Class<?>[] types = constructor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = given.computeIfAbsent(types[i], RunBuilder::standIn);
            unused.remove(types[i]);
        }
        try {
            return constructor.newInstance(arguments);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Constructor<?> constructorOf(Class<?> type) {
        Constructor<?>[] constructors = type.getConstructors();
        if (constructors.length != 1) throw new IllegalStateException(type.getSimpleName() + " has " + constructors.length + " public constructors");
        return constructors[0];
    }
}
