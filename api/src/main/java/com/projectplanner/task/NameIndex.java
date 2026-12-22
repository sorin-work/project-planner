package com.projectplanner.task;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds things by a name somebody typed. A name written exactly like that wins, and only when
 * there is none the case is ignored, so that "design" finds the phase "Design" and two tasks
 * called "QA" and "Qa" can still be told apart.
 */
final class NameIndex<T> {

    private final Map<String, List<T>> exact = new HashMap<>();
    private final Map<String, List<T>> anyCase = new HashMap<>();

    void add(String name, T thing) {
        String trimmed = name.trim();
        exact.computeIfAbsent(trimmed, k -> new ArrayList<>()).add(thing);
        anyCase.computeIfAbsent(trimmed.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(thing);
    }

    /** Everything called {@code name}, in the order it was added. */
    List<T> find(String name) {
        String trimmed = name.trim();
        List<T> found = exact.get(trimmed);
        return found != null ? found : anyCase.getOrDefault(trimmed.toLowerCase(Locale.ROOT), List.of());
    }
}
