package com.walpro.autobuilder.core.build.inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T2-FF instrument, off unless asked ({@code -Dt2ff.tree=<tree> -Dt2ff.log=<its compile output>}): the resolver applied
 * in place to the inference-conflict sites the compile reported. Prints what it changed; compile again by hand.
 */
@EnabledIfSystemProperty(named = "t2ff.tree", matches = ".+")
class ExpressionTypeWitnessLiveTest {

    @Test
    void witnessesTheReportedSites() throws Exception {
        Path tree = Path.of(System.getProperty("t2ff.tree"));
        String log = Files.readString(Path.of(System.getProperty("t2ff.log")));
        Matcher m = Pattern.compile("(/\\S+?\\.java):\\[(\\d+),\\d+\\] incompatible types: inference variable").matcher(log);
        Map<String, List<Integer>> sites = new java.util.LinkedHashMap<>();
        while (m.find()) sites.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(Integer.parseInt(m.group(2)));
        for (var e : sites.entrySet()) {
            Path file = Path.of(e.getKey());
            List<String> summaries = new ArrayList<>();
            String out = ExpressionTypeWitnessResolver.witnessed(Files.readString(file), e.getValue(), summaries);
            if (out != null) Files.writeString(file, out);
            System.out.println("T2-FF " + file.getFileName() + " " + e.getValue() + " -> " + summaries);
        }
    }
}
