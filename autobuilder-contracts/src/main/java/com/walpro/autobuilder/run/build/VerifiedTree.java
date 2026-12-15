package com.walpro.autobuilder.run.build;

import java.util.Map;
import java.util.Set;

public record VerifiedTree(String gate, BuildOutcome build, Map<String, String> baseline, Map<String, String> inputs,
                           Map<String, String> writes, Set<String> deletions) {
    public VerifiedTree {
        baseline = Map.copyOf(baseline);
        inputs = Map.copyOf(inputs);
        writes = Map.copyOf(writes);
        deletions = Set.copyOf(deletions);
    }
}
