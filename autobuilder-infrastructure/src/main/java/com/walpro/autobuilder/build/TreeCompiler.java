package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Optional;

/**
 * T4-ME: whether a tree compiles, asked of the verifier for the compile probe and the merge. Its answer is given as the
 * {@link BuildOutcome} that their repairs, the prompts and the records read.
 */
@Slf4j
@Component
public class TreeCompiler {

    private final BuildTool builds;
    private final TreeVerification verification;
    private final String command;
    private final String withTestsCommand;

    @Autowired
    public TreeCompiler(
            BuildTool builds, TreeVerification verification,
            // The command that compiles the target project.
            @Value("${autobuilder.build.command:mvn compile}") String command,
            // Build command used when the staged mutation ITSELF touches test sources.
            @Value("${autobuilder.build.test-scope-command:mvn test-compile}") String withTestsCommand) {
        this.builds = builds;
        this.verification = verification;
        this.command = command;
        this.withTestsCommand = withTestsCommand;
    }

    /** With the built-in verifier over {@code builds} and nothing recorded, for tests. */
    public static TreeCompiler unrecorded(BuildTool builds) {
        return new TreeCompiler(builds, new TreeVerification(new BuiltInVerifier("", "", builds, null, null),
                CapabilityRunner.unrecorded()), "mvn compile", "mvn test-compile");
    }

    /** False when builds are switched off; every compile is then {@code SKIPPED}. */
    public boolean isEnabled() {
        return builds.isEnabled();
    }

    /** Why the project journal does not let trees be compiled, as after a revocation; empty when it does, or builds are off. */
    public Optional<String> withheld() {
        return isEnabled() ? verification.withheld() : Optional.empty();
    }

    /** Whether {@code tree} compiles, to choose the next step: recorded nowhere. */
    public BuildOutcome look(Path tree, String cycleId, boolean withTests) {
        return compile(tree, cycleId, withTests, null);
    }

    /** Whether {@code tree} compiles, for a merge that rests on the answer: an attempt for {@code scope}'s goal. */
    public BuildOutcome decide(Path tree, CapabilityRunner.Scope scope) {
        return compile(tree, scope.cycle(), false, scope);
    }

    private BuildOutcome compile(Path tree, String cycleId, boolean withTests, CapabilityRunner.Scope scope) {
        var request = VerificationCapability.Request.compiling(tree.toString(), cycleId, withTests);
        long startedAt = System.nanoTime();
        var answer = scope == null ? verification.look(request) : verification.decide(request, scope);
        long tookMs = (System.nanoTime() - startedAt) / 1_000_000L;
        String asked = withTests ? withTestsCommand : command;
        return switch (answer) {
            case VerificationCapability.Passed passed ->
                    new BuildOutcome(BuildResult.COMPILE_OK, "", tookMs, asked, cycleId);
            case VerificationCapability.Failed failed -> new BuildOutcome(BuildResult.COMPILE_ERROR,
                    failed.output().isBlank() ? failed.reason() : failed.output(), tookMs, asked, cycleId, failed.files());
            case VerificationCapability.NotMeasured unmeasured -> {
                log.info("T4-ME: the compile was not measured: {}", unmeasured.why());
                yield new BuildOutcome(unmeasured.cutOff() ? BuildResult.TIMEOUT : BuildResult.SKIPPED, unmeasured.why(),
                        unmeasured.cutOff() ? tookMs : 0L, asked, cycleId);
            }
        };
    }
}
