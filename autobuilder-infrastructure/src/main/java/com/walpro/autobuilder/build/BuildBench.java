package com.walpro.autobuilder.build;

import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.build.TestRunReport;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The loop's own build executor and test command, run in a spike's tree; reports read as the test gate reads them. */
@Slf4j
public final class BuildBench implements TestBench {
    private final BuildTool builds;
    private final String command;

    /** T4-EK: also runs reverse engineering's library-style claims, on a tree of its own. */
    public BuildBench(BuildTool builds, String command) {
        this.builds = builds;
        this.command = command;
    }

    @Override
    public String compiles(Path tree) {
        long start = System.currentTimeMillis();
        BuildOutcome out = builds.executeIn(tree.toString(), "derived-tests", command);
        if (SurefireReports.ofRun(tree, start).isPresent()) return null;
        if (out.errorFiles().isEmpty() && out.result() != BuildResult.COMPILE_ERROR) {
            return null;
        }
        return out.stderrTail() == null || out.stderrTail().isBlank() ? "the build failed" : out.stderrTail();
    }

    @Override
    public Map<String, Boolean> run(Path tree, Map<String, String> tests) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        outcomes(tree, tests).forEach((p, o) -> result.put(p, o.passed()));
        return result;
    }

    @Override
    public Map<String, Outcome> outcomes(Path tree, Map<String, String> tests) {
        Map<String, Outcome> result = new LinkedHashMap<>();
        Map<String, String> left = new LinkedHashMap<>(tests);
        try {
            for (Map.Entry<String, String> t : left.entrySet()) {
                Path p = tree.resolve(t.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, t.getValue());
            }
            // A test that does not compile takes the run down with it: drop it (it failed here), and run the rest.
            for (int round = 0; round <= tests.size() && !left.isEmpty(); round++) {
                long start = System.currentTimeMillis();
                BuildOutcome out = builds.executeIn(tree.toString(), "derived-tests", command);
                Optional<TestRunReport> report = SurefireReports.ofRun(tree, start);
                if (report.isPresent()) {
                    for (String path : left.keySet()) {
                        result.put(path, passed(report.get(), stem(fileName(path))) ? Outcome.PASSED : Outcome.FAILED);
                    }
                    left.clear();
                    break;
                }
                List<String> broken = left.keySet().stream()
                        .filter(path -> out.errorFiles().stream().anyMatch(f -> f.replace('\\', '/').endsWith(path)))
                        .toList();
                if (broken.isEmpty()) break;    // the implementation itself does not build: nothing passes here
                for (String path : broken) {
                    result.put(path, new Outcome(Outcome.Kind.DID_NOT_COMPILE, compilerOn(out.stderrTail(), path)));
                    left.remove(path);
                    Files.deleteIfExists(tree.resolve(path));
                }
            }
        } catch (Exception e) {
            log.warn("T6-U: could not run the requirements' tests on {}: {}", tree, e.getMessage());
        } finally {
            for (String path : tests.keySet()) {
                try {
                    Files.deleteIfExists(tree.resolve(path));
                } catch (Exception ignored) {
                    // a spike keeps no claim test between runs
                }
            }
        }
        for (String path : tests.keySet()) result.putIfAbsent(path, Outcome.NOT_RUN);
        return result;
    }

    /** The compiler's first line about the file at {@code path}, or a plain statement when the output names it nowhere. */
    static String compilerOn(String output, String path) {
        String file = fileName(path);
        if (output != null) {
            for (String l : output.split("\\R")) {
                if (l.contains(file) && l.contains("ERROR")) {
                    String t = l.substring(l.indexOf(file)).strip();
                    return t.length() <= 300 ? t : t.substring(0, 300) + " ...";
                }
            }
        }
        return file + " does not compile";
    }

    @Override
    public String failures(Path tree, Map<String, String> tests, Set<String> only) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Map.Entry<String, String> t : tests.entrySet()) {
                Path p = tree.resolve(t.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, t.getValue());
            }
            long start = System.currentTimeMillis();
            builds.executeIn(tree.toString(), "derived-tests", command);
            Optional<TestRunReport> report = SurefireReports.ofRun(tree, start);
            Set<String> names = new LinkedHashSet<>();
            for (String p : only) names.add(stem(fileName(p)));
            if (report.isPresent()) {
                for (TestRunReport.Failure f : report.get().failing()) {
                    String cls = f.className().substring(f.className().lastIndexOf('.') + 1);
                    if (!names.contains(cls)) continue;
                    sb.append(cls).append('.').append(f.method()).append(": ")
                            .append(f.message() == null ? f.outcome() : f.message().strip()).append('\n');
                }
            }
        } catch (Exception e) {
            log.warn("T6-U: could not read the failures on {}: {}", tree, e.getMessage());
        } finally {
            for (String path : tests.keySet()) {
                try {
                    Files.deleteIfExists(tree.resolve(path));
                } catch (Exception ignored) {
                    // a tree keeps no claim test between runs
                }
            }
        }
        String out = sb.toString();
        return out.length() > 4000 ? out.substring(0, 4000) : out;
    }

    @Override
    public String report(Path tree, String path, String content) {
        Path p = tree.resolve(path);
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, content);
            long start = System.currentTimeMillis();
            BuildOutcome out = builds.executeIn(tree.toString(), "derived-tests", command);
            Optional<TestRunReport> report = SurefireReports.ofRun(tree, start);
            StringBuilder sb = new StringBuilder();
            if (report.isPresent()) {
                String name = stem(fileName(path));
                for (TestRunReport.Failure f : report.get().failing()) {
                    if (!f.className().equals(name) && !f.className().endsWith("." + name)) continue;
                    sb.append(name).append('.').append(f.method()).append(": ")
                            .append(f.message() == null ? f.outcome() : f.message().strip()).append('\n');
                }
            } else {
                // It did not compile: the compiler's lines about this file, and the two that follow each
                // ("symbol:", "location:").
                String[] lines = out.stderrTail() == null ? new String[0] : out.stderrTail().split("\n");
                String file = fileName(path);
                for (int i = 0; i < lines.length; i++) {
                    if (!lines[i].contains(file)) continue;
                    for (int j = i; j < Math.min(lines.length, i + 3); j++) sb.append(lines[j].strip()).append('\n');
                }
                if (sb.length() == 0 && out.stderrTail() != null) sb.append(out.stderrTail());
            }
            String s = sb.toString();
            return s.length() > 3000 ? s.substring(0, 3000) : s;
        } catch (Exception e) {
            log.warn("T6-U: could not read the report of {} on {}: {}", path, tree, e.getMessage());
            return "";
        } finally {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) {
                // a tree keeps no claim test between runs
            }
        }
    }

    private static boolean passed(TestRunReport report, String simpleName) {
        for (Map.Entry<String, List<TestRunReport.Case>> c : report.byClass().entrySet()) {
            if (!c.getKey().equals(simpleName) && !c.getKey().endsWith("." + simpleName)) continue;
            return !c.getValue().isEmpty() && c.getValue().stream().allMatch(x -> x.outcome() == TestRunReport.Outcome.PASSED);
        }
        return false;
    }

    private static String fileName(String path) {
        String p = path.replace('\\', '/');
        return p.substring(p.lastIndexOf('/') + 1);
    }

    private static String stem(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? fileName : fileName.substring(0, dot);
    }
}
