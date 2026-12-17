package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.service.AutobuilderService;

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
        java.util.Set<Class<?>> parameters = java.util.Set.of(constructor().getParameterTypes());
        for (java.lang.reflect.Field field : test.getClass().getDeclaredFields()) {
            if (!parameters.contains(field.getType())) continue;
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
        // A real (or spied) planner gets the goal progression over it, as in the application; a mocked one a mock.
        Object planner = given.get(com.walpro.autobuilder.goal.GoalPlannerService.class);
        var details = planner == null ? null : org.mockito.Mockito.mockingDetails(planner);
        if (planner != null && !given.containsKey(com.walpro.autobuilder.goal.GoalProgression.class)
                && (!details.isMock() || details.isSpy())) {
            given.put(com.walpro.autobuilder.goal.GoalProgression.class,
                    Progression.of((com.walpro.autobuilder.goal.GoalPlannerService) planner));
        }
        if (planner != null && !given.containsKey(com.walpro.autobuilder.goal.GoalCommands.class)
                && (!details.isMock() || details.isSpy())) {
            given.put(com.walpro.autobuilder.goal.GoalCommands.class,
                    Commands.of((com.walpro.autobuilder.goal.GoalPlannerService) planner));
        }
        // The tree sync over the planner: the planner's own when it is real, one mock per mocked planner.
        if (planner != null && !given.containsKey(com.walpro.autobuilder.goal.GoalTreeSync.class)) {
            given.put(com.walpro.autobuilder.goal.GoalTreeSync.class,
                    TreeSync.of((com.walpro.autobuilder.goal.GoalPlannerService) planner));
        }
        // The inputs the planner reads: its commands' own when it is real, one mock per mocked planner.
        if (planner != null && !given.containsKey(com.walpro.autobuilder.goal.purpose.PurposeService.class)) {
            given.put(com.walpro.autobuilder.goal.purpose.PurposeService.class,
                    Purpose.of((com.walpro.autobuilder.goal.GoalPlannerService) planner));
        }
        for (int i = 0; i < types.length; i++) {
            arguments[i] = given.containsKey(types[i]) ? given.get(types[i]) : standIn(types[i]);
            unused.remove(types[i]);
        }
        if (!unused.isEmpty()) throw new IllegalArgumentException("not a constructor parameter of AutobuilderService: " + unused.keySet());
        try {
            return (AutobuilderService) constructor.newInstance(arguments);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An inert mock, except the tuning store: unset, it answers each parameter's code default, as in the application. */
    private static Object standIn(Class<?> type) {
        if (type == com.walpro.autobuilder.platform.TuningParameterStore.class) {
            return new com.walpro.autobuilder.platform.TuningParameterStore(new org.springframework.mock.env.MockEnvironment());
        }
        return org.mockito.Mockito.mock(type);
    }

    private static Constructor<?> constructor() {
        Constructor<?>[] constructors = AutobuilderService.class.getConstructors();
        if (constructors.length != 1) throw new IllegalStateException("AutobuilderService has " + constructors.length + " public constructors");
        return constructors[0];
    }
}
