package com.walpro.autobuilder.analysis.structure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * T4-FD instrument, off unless asked ({@code -Dt4fd.archive=<run-archive dir> -Dt4fd.out=<file>}): every archived
 * run's final tree through the unregistered-injected-type rule, its findings split into those the same-package rule
 * made (T3-CA) and those only the injected-type norm makes (T4-FD), beside the run's own smoke line -- so a new
 * finding on a tree whose jar booted (a false positive) is visible. Asserts nothing.
 */
@EnabledIfSystemProperty(named = "t4fd.archive", matches = ".+")
class UnregisteredInjectedTypeArchiveLiveTest {

    @Test
    void everyArchivedTree() throws Exception {
        Path archive = Path.of(System.getProperty("t4fd.archive"));
        StringBuilder out = new StringBuilder("run\tsmoke\tsame_package\tinjected_norm\n");
        WiringFactsAnalyzer analyzer = new WiringFactsAnalyzer();
        try (Stream<Path> runs = Files.list(archive).sorted()) {
            for (Path run : runs.toList()) {
                Path tar = run.resolve("artifact-src.tar.gz");
                if (!Files.isRegularFile(tar)) continue;
                String smoke = smoke(run.resolve("summary.txt"));
                Path tmp = Files.createTempDirectory("t4fd");
                try {
                    new ProcessBuilder("tar", "-xzf", tar.toString(), "-C", tmp.toString()).inheritIO().start().waitFor();
                    Map<String, String> files = new LinkedHashMap<>();
                    try (Stream<Path> walk = Files.walk(tmp)) {
                        for (Path p : walk.filter(p -> p.toString().endsWith(".java") && p.toString().contains("/main/")).toList()) {
                            files.put(tmp.relativize(p).toString(), Files.readString(p));
                        }
                    }
                    List<WiringFactsAnalyzer.UnregisteredInjectedType> found = analyzer.unregisteredInjectedTypes(files);
                    String same = found.stream().filter(WiringFactsAnalyzer.UnregisteredInjectedType::samePackage)
                            .map(f -> f.typeName() + "@" + f.missingAnnotation()).reduce((a, b) -> a + "," + b).orElse("");
                    String injected = found.stream().filter(f -> !f.samePackage())
                            .map(f -> f.typeName() + "@" + f.missingAnnotation() + "<" + String.join("+", f.peers()) + ">")
                            .reduce((a, b) -> a + "," + b).orElse("");
                    out.append(run.getFileName()).append('\t').append(smoke).append('\t').append(same).append('\t')
                            .append(injected).append('\n');
                } finally {
                    new ProcessBuilder("rm", "-rf", tmp.toString()).start().waitFor();
                }
            }
        }
        Files.writeString(Path.of(System.getProperty("t4fd.out")), out);
    }

    private static String smoke(Path summary) throws Exception {
        if (!Files.isRegularFile(summary)) return "?";
        for (String l : Files.readAllLines(summary)) if (l.startsWith("smoke=")) return l.substring(6);
        return "?";
    }
}
