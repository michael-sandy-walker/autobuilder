package com.walpro.autobuilder;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-MN: the top-level packages form layers, and a package may depend only on packages in layers below its own. The
 * edges that still point upward are listed in {@link #UPWARD} with the number of source files making each one; the list
 * may only shrink. A new upward edge, or more files on a listed one, fails; so does a listed count that is higher than
 * the code now needs -- lower it, so the list stays a true record of what is left to cut.
 *
 * <p>Counts references by name ({@code com.walpro.autobuilder.<package>.}) anywhere in a file, imports and fully
 * qualified uses alike; {@code KernelBoundaryTest} and {@code KernelIsolatedCompileTest} guard the kernel more finely.
 */
class LayerDependencyTest {

    private static final Path SOURCES = Path.of("src/main/java/com/walpro/autobuilder");
    private static final Pattern REFERENCE = Pattern.compile("com\\.walpro\\.autobuilder\\.([a-z_]+)\\b");

    /** Bottom first. Packages in one inner list share a layer and may not depend on each other either way. */
    private static final List<List<String>> LAYERS = List.of(
            List.of("util", "event"),
            List.of("model"),
            List.of("kernel"),
            List.of("persistence"),
            List.of("port"),
            List.of("client"),
            List.of("graph"),
            List.of("protocol"),
            List.of("analysis"),
            List.of("capability"),
            List.of("agent"),
            List.of("goal"),
            List.of("core"),
            List.of("observability"),
            List.of("config"),
            List.of("controller"),
            List.of("tools"),
            List.of("home"),
            List.of("(root)"));

    /** The upward edges left to cut, as {@code "from -> to"} and the files making each, measured 2026-12-10. */
    private static final Map<String, Integer> UPWARD = Map.ofEntries(
            Map.entry("agent -> config", 2),
            Map.entry("agent -> core", 21),
            Map.entry("agent -> goal", 7),
            Map.entry("agent -> observability", 5),
            Map.entry("analysis -> agent", 27),
            Map.entry("analysis -> config", 2),
            Map.entry("analysis -> core", 33),
            Map.entry("analysis -> goal", 8),
            Map.entry("analysis -> observability", 3),
            Map.entry("capability -> agent", 2),
            Map.entry("capability -> config", 1),
            Map.entry("capability -> core", 11),
            Map.entry("capability -> goal", 5),
            Map.entry("client -> core", 3),
            Map.entry("client -> observability", 3),
            Map.entry("client -> protocol", 1),
            Map.entry("core -> config", 4),
            Map.entry("core -> controller", 1),
            Map.entry("core -> observability", 27),
            Map.entry("goal -> config", 2),
            Map.entry("goal -> core", 16),
            Map.entry("goal -> observability", 3),
            Map.entry("graph -> agent", 10),
            Map.entry("graph -> analysis", 2),
            Map.entry("graph -> core", 22),
            Map.entry("graph -> goal", 4),
            Map.entry("model -> analysis", 1),
            Map.entry("observability -> controller", 1),
            Map.entry("port -> client", 1),
            Map.entry("port -> core", 1),
            Map.entry("protocol -> agent", 9),
            Map.entry("protocol -> analysis", 7),
            Map.entry("protocol -> config", 1),
            Map.entry("protocol -> core", 17),
            Map.entry("protocol -> goal", 5));

    @Test
    void packagesDependOnlyDownward_exceptTheListedEdgesLeftToCut() throws IOException {
        Map<String, Integer> layer = new TreeMap<>();
        for (int i = 0; i < LAYERS.size(); i++) for (String p : LAYERS.get(i)) layer.put(p, i);
        Map<String, TreeSet<String>> upward = new TreeMap<>();
        List<String> unplaced = new ArrayList<>();
        try (var files = Files.walk(SOURCES)) {
            for (Path source : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = SOURCES.relativize(source).toString().replace('\\', '/');
                String from = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : "(root)";
                if (!layer.containsKey(from)) {
                    unplaced.add(from);
                    continue;
                }
                var refs = REFERENCE.matcher(Files.readString(source));
                while (refs.find()) {
                    String to = refs.group(1);
                    if (to.equals(from) || !layer.containsKey(to)) continue;
                    if (layer.get(to) >= layer.get(from)) upward.computeIfAbsent(from + " -> " + to, k -> new TreeSet<>()).add(rel);
                }
            }
        }
        assertThat(unplaced).as("packages with no layer -- place each new top-level package in LAYERS").isEmpty();

        List<String> problems = new ArrayList<>();
        upward.forEach((edge, sources) -> {
            Integer allowed = UPWARD.get(edge);
            if (allowed == null) problems.add("new upward edge " + edge + " from " + sources);
            else if (sources.size() > allowed) problems.add(edge + ": " + sources.size() + " files, listed " + allowed + " -- " + sources);
            else if (sources.size() < allowed) problems.add(edge + ": down to " + sources.size() + " files -- lower its count to " + sources.size());
        });
        UPWARD.keySet().stream().filter(edge -> !upward.containsKey(edge))
                .forEach(edge -> problems.add(edge + ": gone -- remove it from the list"));
        assertThat(problems).as("layer violations against the recorded list").isEmpty();
    }
}
