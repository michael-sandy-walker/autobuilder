package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability.Answer;
import com.walpro.autobuilder.capability.api.VerificationCapability.Check;
import com.walpro.autobuilder.capability.api.VerificationCapability.Failed;
import com.walpro.autobuilder.capability.api.VerificationCapability.NotMeasured;
import com.walpro.autobuilder.capability.api.VerificationCapability.Passed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Request;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The verification contract as the build tool answers it: passed, failed with the reason, or not measured. */
class BuiltInVerifierTest {
    @TempDir Path tree;
    private final BuildExecutor builds = mock(BuildExecutor.class);
    private final BuiltInVerifier verifier = new BuiltInVerifier("package", "", builds);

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

    private Answer packaging(BuildResult result, String output) {
        when(builds.executeIn(any(), any(), any())).thenReturn(new BuildOutcome(result, output, 1, "package", "c"));
        return ((CapabilityResult.Success<Answer>) verifier.execute(new Request(Check.PACKAGE, tree.toString(), "c"), null)).output();
    }
}
