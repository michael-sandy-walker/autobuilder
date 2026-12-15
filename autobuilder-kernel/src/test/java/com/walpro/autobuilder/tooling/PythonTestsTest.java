package com.walpro.autobuilder.tooling;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Python tests of the repository's tools run with the suite. Until 2026-11-26 nothing ran them: 26 test files under
 * scripts/ and the Observatory's ran only when a session thought to, so the carry-through cut (T4-FI), the review tool
 * (T6-Y) and the Observatory could break without the build noticing -- and five live-index pins in
 * test_orientation_check.py had been failing unseen since 2026-09-10.
 *
 * <p>{@code AUTOBUILDER_SUITE=1} tells a test that reads the repository's LIVE memory (which every session changes) to
 * skip; such tests run by hand. A file named test_* that is a tool, not a test (test_delta_replay.py,
 * test_coverage_attribution.py), defines no test case and is only imported.
 */
class PythonTestsTest {

    @ParameterizedTest
    @ValueSource(strings = {"scripts", "observatory"})
    void theToolsTestsPass(String dir) throws Exception {
        Assumptions.assumeTrue(Files.isDirectory(Path.of(dir)), "run from the repository root");
        ProcessBuilder pb = new ProcessBuilder("python3", "-m", "unittest", "discover", "-s", dir, "-p", "test_*.py")
                .redirectErrorStream(true);
        pb.environment().put("AUTOBUILDER_SUITE", "1");
        Process p;
        try {
            p = pb.start();
        } catch (java.io.IOException noPython) {
            Assumptions.abort("python3 is not available");
            return;
        }
        // read while it runs, so a full pipe cannot stall the process
        byte[] out = p.getInputStream().readAllBytes();
        boolean done = p.waitFor(300, TimeUnit.SECONDS);
        String text = new String(out, StandardCharsets.UTF_8);
        assertThat(done).as(dir + " tests finished").isTrue();
        assertThat(p.exitValue()).as(text).isZero();
        assertThat(text).as(dir).containsPattern("Ran [1-9]\\d* tests");
    }
}
