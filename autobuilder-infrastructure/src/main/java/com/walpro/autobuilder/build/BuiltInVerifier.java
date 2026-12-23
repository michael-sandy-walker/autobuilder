package com.walpro.autobuilder.build;

import java.nio.file.Path;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Autobuilder's own verifier: the project's build tool run on the tree, its tests run, its artifact read and started.
 */
@Slf4j
@Component
public class BuiltInVerifier implements VerificationCapability {

    private final String packageCommand;

    /**
     * Comma-separated build-config substrings that state application-packaging intent — ecosystem
     * data rows (T4-BM discovery territory), not framework vocabulary. Empty disables the
     * launchable-archive check.
     */
    private final String applicationPackagingMarkers;
    private final BuildTool buildExecutor;
    private final ArtifactLauncher launcher;
    private final SuiteRunner suites;

    /** T5-N: optional behaviour trace — emits {@code build_fix_attempt} with source {@code package-gate}. */
    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** Build command used when the staged mutation ITSELF touches test sources. */
    @Value("${autobuilder.build.test-scope-command:mvn test-compile}")
    private String compileWithTestsCommand = "mvn test-compile";

    public BuiltInVerifier(
            // The command that packages the target project.
            @Value("${autobuilder.build.package-gate.command:mvn package -DskipTests}") String packageCommand,
            // Build-file markers (comma-separated) that make a project an application whose packaging must also produce a runnable artifact.
            @Value("${autobuilder.build.package-gate.application-packaging-markers:spring-boot-maven-plugin}")
            String applicationPackagingMarkers,
            BuildTool buildExecutor, ArtifactLauncher launcher, SuiteRunner suites) {
        this.suites = suites;
        this.launcher = launcher;
        this.packageCommand = packageCommand;
        this.applicationPackagingMarkers = applicationPackagingMarkers;
        this.buildExecutor = buildExecutor;
    }

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "verification"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInVerifier.class))), "Autobuilder's build-tool verifier",
                Set.of(new CapabilityType("autobuilder", "verification", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return buildExecutor.longestBuild().plus(launcher.longestLook());
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        var answer = switch (request.check()) {
            case COMPILE -> compiles(request, null);
            case COMPILE_WITH_TESTS -> compiles(request, compileWithTestsCommand);
            case PACKAGE -> packages(request.tree(), request.cycle());
            case START -> starts(request);
            case TESTS -> suites.run(Path.of(request.tree()), request.cycle());
        };
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }

    /** @param command null for the build tool's own compile command */
    private Answer compiles(Request request, String command) {
        BuildOutcome outcome = buildExecutor.executeIn(request.tree(), request.cycle(), command);
        return switch (outcome.result()) {
            case COMPILE_OK -> new Passed();
            case COMPILE_ERROR -> new Failed(BuildStderrLines.pickBestSingleLine(
                    new QuotedOutput(Path.of(request.tree())).withoutMachinePaths(outcome.stderrTail())), outcome.errorFiles(), false, null,
                    Observed.NOTHING, outcome.stderrTail());
            case TIMEOUT -> new NotMeasured("the compile was stopped at its time limit", true);
            default -> new NotMeasured("the compile ended " + outcome.result()
                    + (outcome.stderrTail().isBlank() ? "" : ": " + outcome.stderrTail()));
        };
    }

    /** T4-AN-8: the project builds into its artifact, and the artifact of an application can be started. */
    private Answer packages(String tree, String cycle) {
        BuildOutcome outcome = buildExecutor.executeIn(tree, cycle, packageCommand);
        log.info("T4-AN-8: package gate result={} (durationMs={})", outcome.result(), outcome.durationMs());
        trace(cycle, outcome);
        if (outcome.result() == BuildResult.COMPILE_ERROR) {
            return new Failed(summarise(outcome.stderrTail(), Path.of(tree)), outcome.errorFiles() == null ? List.of() : outcome.errorFiles(), false);
        }
        if (outcome.result() != BuildResult.COMPILE_OK) return new NotMeasured("the build ended " + outcome.result());
        // A successful packaging can still be unstartable: on 2026-07-02 the loop "resolved"
        // an `Unable to find main class` failure by PINNING a nonexistent class in the build
        // config — with an explicit entry-point declaration the packaging step stops
        // searching and writes the manifest unverified, and the produced jar dies at launch
        // with ClassNotFoundException (false completion #2). Verify the declaration against
        // the build output before accepting the packaging as proof of a runnable artifact.
        return verifyDeclaredEntryPointExists(tree).or(() -> verifyArchiveLaunchable(tree))
                .<Answer>map(reason -> new Failed(reason, List.of(), true)).orElseGet(Passed::new);
    }

    /** T4-BV: the packaged artifact starts, completes as the specification asks, and holds to the criteria. */
    private Answer starts(Request request) {
        var seen = launcher.observe(Path.of(request.tree()), request.cycle(), request.specification(), request.criteria(),
                request.thorough());
        var refuted = seen.refutation();
        var observed = new Observed(seen.launchedAndServed(), seen.criteriaObservedPassing(), seen.claimsObservedPassing(),
                refuted.map(ClaimRefutation::refutedCriteria).orElse(List.of()), seen.criterionProbeMs(), seen.failingApart());
        if (refuted.isPresent()) {
            return new Failed(refuted.get().description(), List.of(), true, refuted.get().claim(), observed);
        }
        // A program that ran to its end serves nothing; that it was started is among what was seen to hold.
        return seen.launchedAndServed() || !seen.claimsObservedPassing().isEmpty() ? new Passed(observed)
                : new NotMeasured("the packaged artifact gave no occasion to judge it");
    }

    private void trace(String cycle, BuildOutcome outcome) {
        if (behaviourLogger == null) return;
        String errorKind = null;
        if (outcome.result() == BuildResult.COMPILE_ERROR) {
            BuildErrorClassifier.Classification c = BuildErrorClassifier.classify(outcome.stderrTail());
            errorKind = c != null && c.kind() != null ? c.kind().name() : null;
        }
        behaviourLogger.buildFixAttempt(cycle, "package-gate", 0, null, errorKind,
                null, List.of(), outcome.result().name(), outcome.durationMs());
    }

    /** Entry-point declaration in the build config (build-tool generalisation is T2-CW's scope). */
    private static final java.util.regex.Pattern DECLARED_ENTRY_POINT =
            java.util.regex.Pattern.compile("<mainClass>\\s*([\\w.$]+)\\s*</mainClass>");

    /**
     * When the build config itself declares an entry-point class, that class must exist in the
     * compiled build output — the declaration silences the packaging step's own search, so it is
     * this check's job to see that the declaration is satisfied. No declaration = empty (the packaging
     * step's own search already verified an entry point exists, or packaging would have failed).
     * Best-effort like the rest of the gate: unreadable config = no answer, never a block.
     */
    private Optional<String> verifyDeclaredEntryPointExists(String tree) {
        try {
            java.nio.file.Path buildDir = java.nio.file.Path.of(tree);
            java.nio.file.Path buildConfig = buildDir.resolve("pom.xml");
            if (!java.nio.file.Files.isRegularFile(buildConfig)) return Optional.empty();
            var matcher = DECLARED_ENTRY_POINT.matcher(java.nio.file.Files.readString(buildConfig));
            if (!matcher.find()) return Optional.empty();
            String declared = matcher.group(1);
            java.nio.file.Path classFile = buildDir.resolve("target/classes/"
                    + declared.replace('.', '/') + ".class");
            if (java.nio.file.Files.isRegularFile(classFile)) return Optional.empty();
            String failure = "packaging succeeded but the build config declares entry point '" + declared
                    + "' and no such class exists in the build output — create the application entry-point class"
                    + " the build config names (or correct the declaration)";
            log.warn("T4-AN-8: {}", failure);
            return Optional.of(failure);
        } catch (Exception e) {
            log.debug("T4-AN-8: declared-entry-point check skipped ({})", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Evasion #3 (2026-07-03 field run 2): the packaging step can succeed while producing an
     * UNLAUNCHABLE plain archive — the build config declared an application-packaging plugin
     * WITHOUT binding its execution (and no parent inheritance bound it), so the packaging goal
     * never ran: exit 0, no entry-point manifest attribute, {@code java -jar} dies with "no main
     * manifest attribute". That defeats {@link #verifyDeclaredEntryPointExists}'s assumption
     * ("no declaration = the packaging step's own search already ran" — no search happened,
     * because the step itself never executed). Deterministic and execution-free: read the
     * produced archive's manifest and require an entry-point attribute.
     *
     * <p>Self-gated the ecosystem-marker way ([[feedback-ecosystem-gated-heuristics]]): the check
     * only applies when the target's OWN build config declares an application-packaging marker —
     * a library project (no marker) produces a plain archive legitimately and gets no opinion.
     * The marker list is config data, not framework vocabulary (T4-BM discovery territory).
     * Best-effort like the rest of the gate: unreadable config/archive = no answer, never a block.
     */
    private Optional<String> verifyArchiveLaunchable(String tree) {
        if (applicationPackagingMarkers == null || applicationPackagingMarkers.isBlank()) {
            return Optional.empty();
        }
        try {
            java.nio.file.Path buildDir = java.nio.file.Path.of(tree);
            java.nio.file.Path buildConfig = buildDir.resolve("pom.xml");
            if (!java.nio.file.Files.isRegularFile(buildConfig)) return Optional.empty();
            String configText = java.nio.file.Files.readString(buildConfig);
            boolean applicationIntent = java.util.Arrays.stream(applicationPackagingMarkers.split(","))
                    .map(String::trim)
                    .filter(m -> !m.isEmpty())
                    .anyMatch(configText::contains);
            if (!applicationIntent) return Optional.empty();

            Optional<java.nio.file.Path> archive = newestArchive(buildDir.resolve("target"));
            if (archive.isEmpty()) return Optional.empty();
            // T1-GD: one home for "can this archive be entered" — the same read this gate used to
            // do inline, and the same one the boot gate now asks before it probes a terminating
            // artifact's criteria. Unchanged in outcome: both treat an unreadable archive as no
            // answer rather than a block.
            if (RunnableJarGuarantee.declaresEntryPoint(archive.get())) return Optional.empty();
            String failure = "packaging succeeded but the produced archive " + archive.get().getFileName()
                    + " carries no entry-point manifest attribute and cannot be launched — the build config"
                    + " declares an application-packaging plugin but its packaging execution never ran;"
                    + " bind the plugin's execution in the build config (or inherit a parent that binds it)"
                    + " so packaging produces a launchable application archive";
            log.warn("T4-AN-8: {}", failure);
            return Optional.of(failure);
        } catch (Exception e) {
            log.debug("T4-AN-8: launchable-archive check skipped ({})", e.getMessage());
            return Optional.empty();
        }
    }

    /** Newest top-level archive in the build output, ignoring the classifier archives. */
    private static Optional<java.nio.file.Path> newestArchive(java.nio.file.Path target) throws java.io.IOException {
        if (!java.nio.file.Files.isDirectory(target)) return Optional.empty();
        try (java.util.stream.Stream<java.nio.file.Path> entries = java.nio.file.Files.list(target)) {
            return entries
                    .filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                        return name.endsWith(".jar")
                                && !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar")
                                && !name.endsWith(".jar.original");
                    })
                    .max(java.util.Comparator.comparingLong(p -> p.toFile().lastModified()));
        }
    }

    /** First diagnostic-bearing lines of the packaging output, capped — feeds a subgoal description.
     *  The lines are quoted as {@link QuotedOutput} gives them: the summary lands verbatim in a goal description. */
    private static String summarise(String stderrTail, Path tree) {
        if (stderrTail == null || stderrTail.isBlank()) return "packaging step failed (no diagnostic output)";
        return stderrTail.lines()
                .map(new QuotedOutput(tree)::of)
                .filter(l -> l.contains("ERROR") || l.toLowerCase(java.util.Locale.ROOT).contains("fail"))
                .filter(l -> !l.replaceAll("\\[ERROR\\]", "").isBlank())
                .limit(3)
                .reduce((a, b) -> a + " | " + b)
                .orElse("packaging step failed (exit != 0)");
    }
}
