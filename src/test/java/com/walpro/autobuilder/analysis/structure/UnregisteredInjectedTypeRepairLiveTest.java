package com.walpro.autobuilder.analysis.structure;

import com.walpro.autobuilder.core.build.InjectedTypeRegistrationRepair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * T4-FD instrument, off unless asked ({@code -Dt4fd.tree=<a run's final tree, extracted>}): the rule's findings on
 * the tree, the repair applied to its files in place -- then build and boot it by hand. Prints what it changed.
 */
@EnabledIfSystemProperty(named = "t4fd.tree", matches = ".+")
class UnregisteredInjectedTypeRepairLiveTest {

    @Test
    void repairsTheTree() throws Exception {
        Path tree = Path.of(System.getProperty("t4fd.tree"));
        Map<String, String> files = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(tree)) {
            for (Path p : walk.filter(p -> p.toString().endsWith(".java") && p.toString().contains("/main/")).toList()) {
                files.put(tree.relativize(p).toString(), Files.readString(p));
            }
        }
        var findings = new WiringFactsAnalyzer().unregisteredInjectedTypes(files);
        System.out.println("T4-FD findings: " + findings);
        for (var r : InjectedTypeRegistrationRepair.plan(files, findings)) {
            String repaired = InjectedTypeRegistrationRepair.apply(files.get(r.path()), r).orElseThrow();
            Files.writeString(tree.resolve(r.path()), repaired);
            System.out.println("T4-FD repaired " + r.path() + " with @" + r.annotation() + " / " + r.importLine());
        }
    }
}
