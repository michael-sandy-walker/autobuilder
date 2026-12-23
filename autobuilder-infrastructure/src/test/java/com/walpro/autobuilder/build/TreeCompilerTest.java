package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.capability.api.VerificationCapability.Answer;
import com.walpro.autobuilder.capability.api.VerificationCapability.Failed;
import com.walpro.autobuilder.capability.api.VerificationCapability.NotMeasured;
import com.walpro.autobuilder.capability.api.VerificationCapability.Observed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Passed;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.build.BuildResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T4-ME: another verifier answers the probe and the merge, and only the merge's question is an attempt. */
class TreeCompilerTest {
    private static final Path TREE = Path.of("tree");
    private final VerificationCapability verifier = mock(VerificationCapability.class);
    private final List<CapabilityRunner.Scope> attempts = new ArrayList<>();
    private final BuildTool noBuilds = mock(BuildTool.class);

    @Test
    void theVerifiersAnswerIsTheOutcome_withTheWholeOutputOfAFailure() {
        var outcome = answering(new Failed("no Ink", List.of("Nib.java"), false, null, Observed.NOTHING, "line 1\nline 2"))
                .look(TREE, "c-probe", false);

        assertThat(outcome.result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(outcome.stderrTail()).isEqualTo("line 1\nline 2");
        assertThat(outcome.errorFiles()).containsExactly("Nib.java");
        assertThat(outcome.command()).isEqualTo("compile");
        assertThat(outcome.cycleId()).isEqualTo("c-probe");
        assertThat(answering(new Failed("no Ink", List.of(), false)).look(TREE, "c", true))
                .satisfies(o -> assertThat(o.stderrTail()).isEqualTo("no Ink"))
                .satisfies(o -> assertThat(o.command()).isEqualTo("compile tests"));
    }

    @Test
    void aCompileCutOffIsATimeout_anyOtherMissingAnswerIsNone() {
        assertThat(answering(new NotMeasured("too long", true)).look(TREE, "c", false).result()).isEqualTo(BuildResult.TIMEOUT);
        assertThat(answering(new NotMeasured("withdrawn")).look(TREE, "c", false).result()).isEqualTo(BuildResult.SKIPPED);
    }

    @Test
    void onlyAQuestionAMergeRestsOnIsAnAttempt() {
        var compiler = answering(new Passed());
        var scope = new CapabilityRunner.Scope("cycle", List.of("goal"));

        assertThat(compiler.look(TREE, "c", false).result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(attempts).isEmpty();
        assertThat(compiler.decide(TREE, scope).result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(attempts).containsExactly(scope);
    }

    private TreeCompiler answering(Answer answer) {
        when(verifier.descriptor()).thenReturn(new BuiltInVerifier("", "", noBuilds, null, null).descriptor());
        when(verifier.execute(any(), any())).thenReturn(new CapabilityResult.Success<>(answer, List.of(), Map.of()));
        var recording = new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope, Predicate<O> usable) {
                attempts.add(scope);
                return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
            }
        };
        return new TreeCompiler(noBuilds, new TreeVerification(verifier, recording), "compile", "compile tests");
    }
}
