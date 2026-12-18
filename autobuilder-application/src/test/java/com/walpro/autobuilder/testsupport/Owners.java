package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalFixture;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * T4-MD step 8: an owner of the goal package for a test's {@link GoalFixture} -- the fixture's own when it is real (or a
 * spy over a real one), and for a mocked fixture a mock of the owner that answers each call the way the fixture mock
 * was stubbed for the method of the same name (Mockito's default where the fixture has none), one per fixture and
 * owner, so a stub or a verification on either reaches the same calls.
 */
final class Owners {

    private static final Map<GoalFixture, Map<Class<?>, Object>> MOCKED = Collections.synchronizedMap(new IdentityHashMap<>());

    private Owners() {
    }

    static boolean isMocked(GoalFixture goals) {
        var details = Mockito.mockingDetails(goals);
        return details.isMock() && !details.isSpy();
    }

    @SuppressWarnings("unchecked")
    static <T> T of(GoalFixture goals, Class<T> type, Function<GoalFixture, T> own) {
        if (goals == null) return null;
        if (!isMocked(goals)) return own.apply(goals);
        return (T) MOCKED.computeIfAbsent(goals, g -> Collections.synchronizedMap(new java.util.HashMap<>()))
                .computeIfAbsent(type, t -> Mockito.mock(type, invocation -> {
                    Method asked = invocation.getMethod();
                    Method same = find(asked);
                    if (same == null) return Mockito.RETURNS_DEFAULTS.answer(invocation);
                    same.setAccessible(true);
                    Object answer = same.invoke(goals, invocation.getArguments());
                    if (answer == null && asked.getReturnType() != same.getReturnType()) {
                        return Mockito.RETURNS_DEFAULTS.answer(invocation);
                    }
                    return answer;
                }));
    }

    private static Method find(Method asked) {
        for (Class<?> c = GoalFixture.class; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(asked.getName(), asked.getParameterTypes());
                return asked.getReturnType().isAssignableFrom(m.getReturnType()) ? m : null;
            } catch (NoSuchMethodException ignored) {
                // not the fixture's
            }
        }
        return null;
    }
}
