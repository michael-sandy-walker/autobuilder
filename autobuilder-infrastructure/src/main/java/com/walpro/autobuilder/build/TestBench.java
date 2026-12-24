package com.walpro.autobuilder.build;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Runs a tree's tests: the loop's own build executor and test command, in a tree of the spikes. */
public interface TestBench {
    /** Null when the tree compiles, else what the compiler said. */
    String compiles(Path tree);

    /** For each test path (relative to the tree), whether every case of it passed there. */
    Map<String, Boolean> run(Path tree, Map<String, String> tests);

    /**
     * T1-GN: for each test path, how its run ENDED -- passed, failed, did not compile (with the compiler's words for
     * that file), or never ran (the tree itself did not build). {@link #run} reads only "passed or not"; a test that
     * does not compile says nothing about the code it was written against, and a caller judging that code from it
     * must be able to tell. A bench that cannot tell answers from {@link #run}.
     */
    default Map<String, Outcome> outcomes(Path tree, Map<String, String> tests) {
        Map<String, Outcome> out = new LinkedHashMap<>();
        run(tree, tests).forEach((p, ok) -> out.put(p, ok ? Outcome.PASSED : Outcome.FAILED));
        return out;
    }

    /** What the runner reported for the tests at {@code only}, all of {@code tests} run together -- never a source. */
    default String failures(Path tree, Map<String, String> tests, Set<String> only) {
        return "";
    }

    /** What the build reported for the one test at {@code path} in {@code tree}: its failures, or the compiler's. */
    default String report(Path tree, String path, String content) {
        return "";
    }

    /** How one test's run ended; {@code detail} is the compiler's words for a test that did not compile. */
    record Outcome(Kind kind, String detail) {
        public enum Kind { PASSED, FAILED, DID_NOT_COMPILE, NOT_RUN }

        public static final Outcome PASSED = new Outcome(Kind.PASSED, null), FAILED = new Outcome(Kind.FAILED, null),
                NOT_RUN = new Outcome(Kind.NOT_RUN, null);

        public boolean passed() {
            return kind == Kind.PASSED;
        }
    }
}
