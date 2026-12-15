package com.walpro.autobuilder;

import com.walpro.autobuilder.testsupport.SourceRoots;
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
 * T4-MN: the top-level packages form layers, and a package may depend only on packages in layers below its own, so
 * the package graph has no cycle. A new top-level package must be placed in {@link #LAYERS}.
 *
 * <p>Counts references by name ({@code com.walpro.autobuilder.<package>.}) anywhere in a file, imports, fully
 * qualified uses and doc links alike; {@code KernelBoundaryTest} and the kernel module (no dependencies) guard the
 * kernel more finely. When a lower package needs something from a higher one, the usual cuts are: move a plain type
 * down (most often to {@code run}), or give the lower package an interface the higher one implements
 * ({@code analysis.GoalReadings}, {@code goal.GoalTreeObserver}, {@code build.StuckReporter}).
 */
class LayerDependencyTest {

    private static final Path PACKAGE = Path.of("com/walpro/autobuilder");
    private static final Pattern REFERENCE = Pattern.compile("com\\.walpro\\.autobuilder\\.([a-z_]+)\\b");

    /** Bottom first. Packages in one inner list share a layer and may not depend on each other either way. */
    private static final List<List<String>> LAYERS = List.of(
            List.of("util", "event"),
            List.of("model"),
            List.of("settings"),
            List.of("kernel"),
            List.of("persistence"),
            List.of("platform"),
            List.of("run"),
            List.of("port"),
            List.of("client"),
            List.of("investigate"),
            List.of("graph"),
            List.of("structure"),
            List.of("build"),
            List.of("protocol"),
            List.of("analysis"),
            List.of("capability"),
            List.of("agent"),
            List.of("goal"),
            List.of("adapter"),
            List.of("core"),
            List.of("roles"),
            List.of("observability"),
            List.of("config"),
            List.of("controller"),
            List.of("tools"),
            List.of("home"),
            List.of("(root)"));

    @Test
    void packagesDependOnlyOnLowerLayers() throws IOException {
        Map<String, Integer> layer = new TreeMap<>();
        for (int i = 0; i < LAYERS.size(); i++) for (String p : LAYERS.get(i)) layer.put(p, i);
        Map<String, TreeSet<String>> upward = new TreeMap<>();
        List<String> unplaced = new ArrayList<>();
        try (var files = SourceRoots.mainJavaFiles().stream()) {
            for (Path source : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = PACKAGE.relativize(SourceRoots.relative(source)).toString().replace('\\', '/');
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
        upward.forEach((edge, sources) -> problems.add(edge + " from " + sources));
        assertThat(problems).as("references to a package in the same or a higher layer").isEmpty();
    }
}
