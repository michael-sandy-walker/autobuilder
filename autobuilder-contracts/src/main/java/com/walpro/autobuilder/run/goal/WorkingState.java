package com.walpro.autobuilder.run.goal;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A goal's working state -- counters, banks, attempt ids. A goal's definition is not kept here: a key that was part of
 * it (stored that way before 2026-12-16) is refused, read or written, so code that still looks for it fails instead
 * of finding nothing (T4-MD).
 */
final class WorkingState extends HashMap<String, Object> {

    private static Object refuse(Object key) {
        if (key instanceof String name && LegacyGoalDefinition.isDefinitionKey(name)) {
            throw new IllegalArgumentException("'" + name + "' is part of the goal's definition, not its working state:"
                    + " use the goal's typed fields");
        }
        return key;
    }

    @Override
    public Object get(Object key) {
        return super.get(refuse(key));
    }

    @Override
    public Object getOrDefault(Object key, Object defaultValue) {
        return super.getOrDefault(refuse(key), defaultValue);
    }

    @Override
    public boolean containsKey(Object key) {
        return super.containsKey(refuse(key));
    }

    @Override
    public Object put(String key, Object value) {
        return super.put((String) refuse(key), value);
    }

    @Override
    public void putAll(Map<? extends String, ?> entries) {
        entries.keySet().forEach(WorkingState::refuse);
        super.putAll(entries);
    }

    @Override
    public Object putIfAbsent(String key, Object value) {
        return super.putIfAbsent((String) refuse(key), value);
    }

    @Override
    public Object remove(Object key) {
        return super.remove(refuse(key));
    }

    @Override
    public Object computeIfAbsent(String key, Function<? super String, ?> mapping) {
        return super.computeIfAbsent((String) refuse(key), mapping);
    }

    @Override
    public Object computeIfPresent(String key, BiFunction<? super String, ? super Object, ?> remapping) {
        return super.computeIfPresent((String) refuse(key), remapping);
    }

    @Override
    public Object compute(String key, BiFunction<? super String, ? super Object, ?> remapping) {
        return super.compute((String) refuse(key), remapping);
    }

    @Override
    public Object merge(String key, Object value, BiFunction<? super Object, ? super Object, ?> remapping) {
        return super.merge((String) refuse(key), value, remapping);
    }
}
