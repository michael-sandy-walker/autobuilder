package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.engine.StopPolicy;
import com.walpro.autobuilder.core.service.AutobuilderService;
import com.walpro.autobuilder.core.service.RunCoordinator;
import com.walpro.autobuilder.core.service.ProjectLifecycle;
import com.walpro.autobuilder.core.service.RecoveryCoordinator;
import com.walpro.autobuilder.core.service.RunSettings;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds an {@link AutobuilderService} from the collaborators a test names; every other one is an inert Mockito mock
 * (every collaborator is required, as in the application) -- the tuning store a real one with nothing set, and the goal
 * progression and commands the ones of the test's planner when that planner is real. The service's constructor takes each collaborator once and
 * each of a different type, so a collaborator is matched to its parameter by type -- a test never counts positions.
 *
 * <pre>{@code
 * AutobuilderService service = AutobuilderServiceBuilder.service()
 *         .with(RewindService.class, rewinds)
 *         .with(FileService.class, files)
 *         .build();
 * }</pre>
 */
public final class AutobuilderServiceBuilder {

    private final Map<Class<?>, Object> given = new HashMap<>();

    private AutobuilderServiceBuilder() {
    }

    public static AutobuilderServiceBuilder service() {
        return new AutobuilderServiceBuilder();
    }

    public <T> AutobuilderServiceBuilder with(Class<T> type, T collaborator) {
        given.put(type, collaborator);
        return this;
    }

    /** Every field of {@code test} whose type is a constructor parameter -- the test's {@code @Mock}s, typically. */
    public AutobuilderServiceBuilder withFieldsOf(Object test) {
        java.util.Set<Class<?>> parameters = new java.util.HashSet<>(java.util.List.of(constructor().getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(ProjectLifecycle.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(StopPolicy.class).getParameterTypes()));
        parameters.addAll(java.util.List.of(constructorOf(RecoveryCoordinator.class).getParameterTypes()));
        parameters.add(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        parameters.add(com.walpro.autobuilder.core.persistence.RunEndReportService.class);
        parameters.add(com.walpro.autobuilder.core.propose.ProposeStep.class);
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

    public AutobuilderService build() {
        Constructor<?> constructor = constructor();
        Class<?>[] types = constructor.getParameterTypes();
        Object[] arguments = new Object[types.length];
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
        var built = new java.util.concurrent.atomic.AtomicReference<AutobuilderService>();
        given.putIfAbsent(RunSettings.class, Settings.defaults());
        // T4-MC step 3: a real project lifecycle from the same collaborators (a test names each once, for whichever of
        // the two takes it), unless the test gave one.
        if (!given.containsKey(ProjectLifecycle.class)) {
            given.put(ProjectLifecycle.class,
                    construct(constructorOf(ProjectLifecycle.class), unused));
        }
        // T4-MC step 5a: a real stop policy from the same collaborators, unless the test gave one.
        if (!given.containsKey(StopPolicy.class)) {
            given.put(StopPolicy.class, construct(constructorOf(StopPolicy.class), unused));
        }
        // T4-MC step 4: a real recovery coordinator from the same collaborators (the lifecycle and stop policy above
        // among them), unless the test gave one.
        if (!given.containsKey(RecoveryCoordinator.class)) {
            given.put(RecoveryCoordinator.class, construct(constructorOf(RecoveryCoordinator.class), unused));
        }
        // T4-MC step 2: a real run coordinator over the service built here, from the same collaborators, unless the
        // test gave one.
        if (!given.containsKey(RunCoordinator.class)) {
            given.put(RunCoordinator.class, new RunCoordinator(
                    (RunSettings) given.get(RunSettings.class),
                    (java.util.function.Supplier<AutobuilderService>) built::get,
                    (ProjectLifecycle) given.get(ProjectLifecycle.class),
                    (RecoveryCoordinator) given.get(RecoveryCoordinator.class),
                    take(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class, unused),
                    take(com.walpro.autobuilder.core.persistence.RunEndReportService.class, unused),
                    take(com.walpro.autobuilder.core.propose.ProposeStep.class, unused)));
        }
        for (int i = 0; i < types.length; i++) {
            arguments[i] = given.containsKey(types[i]) ? given.get(types[i]) : standIn(types[i]);
            unused.remove(types[i]);
        }
        if (!unused.isEmpty()) throw new IllegalArgumentException("not a constructor parameter of AutobuilderService, ProjectLifecycle, StopPolicy, RecoveryCoordinator or RunCoordinator: " + unused.keySet());
        try {
            AutobuilderService service = (AutobuilderService) constructor.newInstance(arguments);
            built.set(service);
            return service;
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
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

    /** The given collaborator of {@code type}, else a stand-in -- and one of the parameters the build used. */
    @SuppressWarnings("unchecked")
    private <T> T take(Class<T> type, Map<Class<?>, Object> unused) {
        unused.remove(type);
        if (!given.containsKey(type)) given.put(type, standIn(type));
        return (T) given.get(type);
    }

    /** Builds {@code type} through its one public constructor from the given collaborators, else stand-ins. */
    private Object construct(Constructor<?> constructor, Map<Class<?>, Object> unused) {
        Class<?>[] types = constructor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = given.containsKey(types[i]) ? given.get(types[i]) : standIn(types[i]);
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

    private static Constructor<?> constructor() {
        Constructor<?>[] constructors = AutobuilderService.class.getConstructors();
        if (constructors.length != 1) throw new IllegalStateException("AutobuilderService has " + constructors.length + " public constructors");
        return constructors[0];
    }
}
