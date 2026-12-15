package com.walpro.autobuilder.run.build;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

public record CandidateSuite(
        BuildOutcome build, Optional<TestRunReport> report, Optional<String> blocker, Set<String> uncompiled,
        Map<String, String> verifiedInputs, Map<String, String> placedInputs
) {
    public CandidateSuite(BuildOutcome build, Optional<TestRunReport> report, Optional<String> blocker,
                          Set<String> uncompiled, Map<String, String> verifiedInputs) {
        this(build, report, blocker, uncompiled, verifiedInputs, Map.of());
    }

    public CandidateSuite(BuildOutcome build, Optional<TestRunReport> report, Optional<String> blocker,
                          Set<String> uncompiled) {
        this(build, report, blocker, uncompiled, Map.of());
    }

    public CandidateSuite {
        uncompiled = Set.copyOf(uncompiled);
        verifiedInputs = verifiedInputs == null ? Map.of() : Map.copyOf(verifiedInputs);
        placedInputs = placedInputs == null ? Map.of() : Map.copyOf(placedInputs);
    }

    public CandidateSuite withInputs(Map<String, String> inputs, Map<String, String> placed) {
        return new CandidateSuite(build, report, blocker, uncompiled, inputs, placed);
    }

    /**
     * Whether the suite ran on {@code tree}: every file of it read the same while the suite ran. Restoration may
     * add accepted derived tests beside it; a file it replaced fails the check.
     */
    public boolean ranOn(Map<String, String> tree) {
        return !tree.isEmpty() && !verifiedInputs.isEmpty() && verifiedInputs.entrySet().containsAll(tree.entrySet());
    }

    public boolean measuredPass() {
        return build.result() == BuildResult.COMPILE_OK && blocker.isEmpty()
                && report.filter(value -> value.passes() && value.run() > value.skipped()).isPresent();
    }

    public static CandidateSuite abstained(String reason) {
        return new CandidateSuite(BuildOutcome.skipped(reason), Optional.empty(), Optional.empty(), Set.of());
    }
}
