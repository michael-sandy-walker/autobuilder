package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability.Answer;
import com.walpro.autobuilder.capability.api.VerificationCapability.Failed;
import com.walpro.autobuilder.capability.api.VerificationCapability.NotMeasured;
import com.walpro.autobuilder.capability.api.VerificationCapability.Observed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Passed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Request;
import com.walpro.autobuilder.capability.api.VerificationCapability.Suite;
import com.walpro.autobuilder.capability.api.VerificationCapability.TestCase;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The verification contract as the build tool answers it: passed, failed with the reason, or not measured. */
class BuiltInVerifierTest {
    @TempDir Path tree;
    private final BuildExecutor builds = mock(BuildExecutor.class);
    private final BuiltInVerifier verifier = new BuiltInVerifier("package", "", builds, null, new SuiteRunner("test", builds));

    @Test
    void aTreeThatBuildsPasses() {
        assertThat(packaging(BuildResult.COMPILE_OK, "")).isEqualTo(new Passed());
    }

    @Test
    void aBrokenBuildFailsInTheToolsWords() {
        assertThat(packaging(BuildResult.COMPILE_ERROR, "[INFO] x\n[ERROR] Unable to find main class"))
                .isInstanceOfSatisfying(Failed.class, failed -> {
                    assertThat(failed.reason()).contains("Unable to find main class");
                    assertThat(failed.builds()).isFalse();
                });
    }

    @Test
    void anArtifactThatCannotStartFailsAlthoughTheTreeBuilds_andTheSourcesStayAsTheyWere() throws Exception {
        String pom = "<project><mainClass>demo.Missing</mainClass></project>";
        Files.writeString(tree.resolve("pom.xml"), pom);

        assertThat(packaging(BuildResult.COMPILE_OK, "")).isInstanceOfSatisfying(Failed.class, failed -> {
            assertThat(failed.reason()).contains("demo.Missing");
            assertThat(failed.builds()).isTrue();
        });
        assertThat(tree.resolve("pom.xml")).hasContent(pom);
    }

    @Test
    void aBuildThatDidNotFinishSaysNothingAboutTheTree() {
        assertThat(packaging(BuildResult.TIMEOUT, "")).isEqualTo(new NotMeasured("the build ended TIMEOUT"));
    }

    /** The hosts repair from the compiler's own words, so they come whole; only the reason is made to be quoted. */
    @Test
    void aFailedCompileGivesItsReasonAndTheWholeOutput() {
        String output = "[ERROR] " + tree + "/src/main/java/Nib.java:[3,9] incompatible types: Ink\n[ERROR] done\n";
        when(builds.executeIn(any(), any(), isNull())).thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR, output, 1, "compile", "c",
                List.of("Nib.java")));

        assertThat(compiling(false)).isInstanceOfSatisfying(Failed.class, failed -> {
            assertThat(failed.output()).isEqualTo(output);
            assertThat(failed.reason()).isEqualTo("src/main/java/Nib.java:[3,9] incompatible types: Ink");
            assertThat(failed.files()).containsExactly("Nib.java");
            assertThat(failed.builds()).isFalse();
        });
    }

    @Test
    void theTestsAreCompiledOnlyWhereAsked_andACompileCutOffIsToldFromOneNotMade() {
        when(builds.executeIn(any(), any(), isNull())).thenReturn(new BuildOutcome(BuildResult.TIMEOUT, "", 1, "compile", "c"));
        when(builds.executeIn(any(), any(), eq("mvn test-compile"))).thenReturn(BuildOutcome.skipped("switched off"));

        assertThat(compiling(false)).isInstanceOfSatisfying(NotMeasured.class, n -> assertThat(n.cutOff()).isTrue());
        assertThat(compiling(true)).isInstanceOfSatisfying(NotMeasured.class, n -> {
            assertThat(n.cutOff()).isFalse();
            assertThat(n.why()).contains("switched off");
        });
    }

    private Answer compiling(boolean withTests) {
        return ((CapabilityResult.Success<Answer>) verifier.execute(Request.compiling(tree.toString(), "c", withTests), null)).output();
    }

    @Test
    void testsThatRanAreAnsweredOneByOne() throws Exception {
        assertThat(tests(BuildResult.COMPILE_ERROR, "Tests run: 2, Failures: 1, Errors: 0", """
                <testsuite name="NibTest"><testcase classname="NibTest" name="dries"/>
                <testcase classname="NibTest" name="widens"><failure message="expected 1 but was 2"/></testcase></testsuite>"""))
                .isInstanceOfSatisfying(Failed.class, failed -> {
                    assertThat(failed.builds()).isTrue();
                    assertThat(failed.seen().suite()).isEqualTo(new Suite(Suite.Run.REPORTED, List.of(
                            new TestCase("NibTest", "dries", TestCase.Outcome.PASSED, null, null),
                            new TestCase("NibTest", "widens", TestCase.Outcome.FAILED, "expected 1 but was 2", null))));
                });
    }

    @Test
    void testsThatDoNotCompileOrDoNotEndFail_eachSayingWhich() throws Exception {
        assertThat(tests(BuildResult.COMPILE_ERROR, "[ERROR] " + tree + "/src/test/java/NibTest.java:[3,1] cannot find symbol", null))
                .isInstanceOfSatisfying(Failed.class, failed -> {
                    assertThat(failed.builds()).isFalse();
                    assertThat(failed.reason()).contains("src/test/java/NibTest.java:3").doesNotContain(tree.toString());
                    assertThat(failed.seen().suite()).isEqualTo(Suite.NOT_RUN);
                });
        assertThat(tests(BuildResult.TIMEOUT, "", null)).isInstanceOfSatisfying(Failed.class, failed ->
                assertThat(failed.seen().suite().run()).isEqualTo(Suite.Run.UNFINISHED));
    }

    @Test
    void aTreeWithoutTestsPassesAndSaysThatNoneWasSeen() throws Exception {
        var none = new Passed(Observed.of(new Suite(Suite.Run.UNREPORTED, List.of())));
        assertThat(tests(BuildResult.COMPILE_OK, "", null)).isEqualTo(none);
        assertThat(tests(BuildResult.COMPILE_ERROR, "[ERROR] No tests to run", null)).isEqualTo(none);
        assertThat(tests(BuildResult.SKIPPED, "", null)).isInstanceOf(NotMeasured.class);
    }

    private Answer tests(BuildResult result, String output, String report) throws Exception {
        when(builds.executeIn(any(), any(), eq("test"))).thenAnswer(call -> {
            if (report != null) {
                var file = Files.createDirectories(tree.resolve("target/surefire-reports")).resolve("TEST-NibTest.xml");
                Files.writeString(file, report);
                Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 2_000));
            }
            return new BuildOutcome(result, output, 1, "test", "c");
        });
        return ((CapabilityResult.Success<Answer>) verifier.execute(Request.tests(tree.toString(), "c"), null)).output();
    }

    private Answer packaging(BuildResult result, String output) {
        when(builds.executeIn(any(), any(), any())).thenReturn(new BuildOutcome(result, output, 1, "package", "c"));
        return ((CapabilityResult.Success<Answer>) verifier.execute(Request.packaging(tree.toString(), "c"), null)).output();
    }
}
