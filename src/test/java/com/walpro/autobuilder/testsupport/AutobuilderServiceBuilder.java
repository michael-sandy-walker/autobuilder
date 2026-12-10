package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.core.service.AutobuilderService;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds an {@link AutobuilderService} from the collaborators a test names; every other one is null. The service's
 * constructor takes each collaborator once and each of a different type, so a collaborator is matched to its
 * parameter by type -- a test never counts positions.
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

    public AutobuilderService build() {
        Constructor<?>[] constructors = AutobuilderService.class.getConstructors();
        if (constructors.length != 1) throw new IllegalStateException("AutobuilderService has " + constructors.length + " public constructors");
        Constructor<?> constructor = constructors[0];
        Class<?>[] types = constructor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        Map<Class<?>, Object> unused = new HashMap<>(given);
        for (int i = 0; i < types.length; i++) {
            arguments[i] = given.get(types[i]);
            unused.remove(types[i]);
        }
        if (!unused.isEmpty()) throw new IllegalArgumentException("not a constructor parameter of AutobuilderService: " + unused.keySet());
        try {
            return (AutobuilderService) constructor.newInstance(arguments);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }
}
