package com.walpro.autobuilder.build;

import com.walpro.autobuilder.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
/**
 * T4-AN-8: runnable-artifact gate. The per-cycle probes are compile-only, and an application
 * entry point is not needed to compile — so an artifact with every endpoint present at source
 * level but no startable application class sails through every gate (observed 2026-06-12: run-2
 * terminal artifact had no bootstrap class and no {@code main}; recurring across the backup
 * corpus). The build tool's own packaging step is the deterministic, framework-neutral check:
 * for executable-application projects it fails when no entry point exists, and the project's
 * build config decides what "packageable" means.
 *
 * <p>Called at the root-closure edge, where "this is a finished application" is asserted, and
 * (T2-EQ) once per tree change that leaves the sources compiling — the post-merge COMPILE_OK
 * branch of {@code MergeAgent}. The earlier contract was closure-edge-only "never per-cycle
 * (cost)", which held the cost down at the price of never firing: a run that halts on a
 * convergence stall never reaches closure, measured at 0 invocations across 65 cycles. Keyed to
 * merges rather than cycles, it runs once per change instead of once per attempt.
 *
 * <p>Best-effort by contract: disabled gate, disabled build executor, or a SKIPPED/TIMEOUT
 * outcome all return empty (no blocker) — packaging observation is a closure-hardening signal,
 * and an environment hiccup must not wedge an otherwise-clean completion.
 */
@Slf4j
@Component
public class PackageGate {

    /**
     * T1-HD: a successful build of the merged code is reported to the stuck layer, so a build failure it counted from
     * rejected candidates goes back to watching. A provider, as in {@code TestRunGate}: the stuck layer reaches the
     * build gates, so it cannot be injected directly.
     */
    @Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.walpro.autobuilder.build.StuckReporter> stuckLayer;

    private void reportBuildSucceeded(String cycleId) {
        if (stuckLayer == null) return;
        var layer = stuckLayer.getIfAvailable();
        if (layer != null) layer.buildSucceeded(cycleId);
    }


    /** T4-CQ: operator-declared paths no writer may touch; optional in narrow tests. */
    @Autowired(required = false)
    private ProtectedPaths protectedPaths;

    @Setter
    @Autowired(required = false)
    private StagedPomRepair stagedPomRepair;

    private final boolean enabled;
    private final String packageCommand;
    private final BuildExecutor buildExecutor;
    private final VerificationCapability verifier;
    private final CapabilityRunner runner;

    @Value("${file.base-path}")
    @Setter
    private String fileBasePath;

    @Autowired
    public PackageGate(
            // Whether the completion edge requires the project to package.
            @Value("${autobuilder.build.package-gate.enabled:true}") boolean enabled,
            // The command that packages the target project; named in the record of a repair it proved.
            @Value("${autobuilder.build.package-gate.command:mvn package -DskipTests}") String packageCommand,
            BuildExecutor buildExecutor, VerificationCapability verifier, CapabilityRunner runner) {
        if (!verifier.descriptor().contracts().contains(VerificationCapability.CONTRACT)) {
            throw new IllegalArgumentException("Verifier " + verifier.descriptor().reference()
                    + " does not answer the verification contract " + VerificationCapability.CONTRACT);
        }
        this.enabled = enabled;
        this.packageCommand = packageCommand;
        this.buildExecutor = buildExecutor;
        this.verifier = verifier;
        this.runner = runner;
    }

    /** T1-GH: whether the completion edge packages the project at all -- read by the capability manifest. */
    public boolean isLive() {
        return enabled && buildExecutor.isEnabled();
    }

    /** With the built-in verifier and nothing recorded, for tests; no markers: the launchable-archive check is off. */
    public PackageGate(boolean enabled, String packageCommand, String applicationPackagingMarkers, BuildExecutor buildExecutor) {
        this(enabled, packageCommand, buildExecutor,
                new BuiltInVerifier(packageCommand, applicationPackagingMarkers, buildExecutor), CapabilityRunner.unrecorded());
    }

    public PackageGate(boolean enabled, String packageCommand, BuildExecutor buildExecutor) {
        this(enabled, packageCommand, "", buildExecutor);
    }

    /**
     * Runs the package-level build once. Returns a short failure summary when the artifact
     * is not packageable (→ caller refuses completion and injects the summary as a work item),
     * or empty when the artifact packages clean — or when no answer could be obtained
     * (gate/executor disabled, timeout): no observation is never treated as failure.
     */
    /**
     * T6-J: optional cost tracking. Absent means the gate behaves exactly as before — timing can
     * only ever observe, never gate.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private BuildCostTracker buildCostTracker;

    /** Whether the project packages: a look, recorded nowhere. */
    public Optional<String> verifyPackageable(String cycleId) {
        return observe(liveTree(), cycleId, null, true).blocker();
    }

    /** As {@link #verifyPackageable}, for a closure that rests on the answer: an attempt for {@code scope}'s goal. */
    public PackageObservation observePackageable(CapabilityRunner.Scope scope) {
        return observe(liveTree(), scope.cycle(), scope, true);
    }

    /** Whether the candidate in {@code tree} packages, for an acceptance that rests on the answer. */
    public PackageObservation observePackageableIn(Path tree, CapabilityRunner.Scope scope) {
        return observe(tree.toAbsolutePath().normalize(), scope.cycle(), scope, true);
    }

    /**
     * @param buildResult   how the build ended; {@code SKIPPED} when nothing was measured
     * @param blocker       why the project does not package; empty when it does, and when nothing was measured
     * @param repairedInput whether the gate changed the tree before it was measured
     * @param errorFiles    T1-IE: the files the packaging build's compiler errors named (empty when none did)
     */
    public record PackageObservation(BuildResult buildResult, Optional<String> blocker, boolean repairedInput,
                                     List<String> errorFiles) {
        public PackageObservation {
            errorFiles = errorFiles == null ? List.of() : List.copyOf(errorFiles);
        }

        public PackageObservation(BuildResult buildResult, Optional<String> blocker, boolean repairedInput) {
            this(buildResult, blocker, repairedInput, List.of());
        }
    }

    /** The project's own tree, where its builds run; null when none is configured. */
    private Path liveTree() {
        String root = buildExecutor.resolveWorkingDir(fileBasePath);
        return root == null ? null : Path.of(root).toAbsolutePath().normalize();
    }

    /** @param scope what the measurement is an attempt for; null when nothing rests on it */
    private PackageObservation observe(Path tree, String cycleId, CapabilityRunner.Scope scope, boolean allowRepair) {
        long t0 = System.nanoTime();
        try {
            return repairAndMeasure(tree, cycleId, scope, allowRepair);
        } finally {
            if (buildCostTracker != null) {
                buildCostTracker.record(cycleId, "package-gate", (System.nanoTime() - t0) / 1_000_000L);
            }
        }
    }

    /**
     * T4-DO's deterministic packaging repair, reachable before the ordinary package check.
     * In staged mode the repair must first produce a runnable archive in a disposable tree.
     *
     * <p><b>T2-FK: extracted so the repair is not rationed by an observation budget.</b> It used
     * to exist only inside the check itself, so it could fire only when something
     * chose to package. Measured on run {@code 2026-09-21_14-29-16}: the per-cycle route
     * ({@code BehaviouralSelfCheck}) ran ONCE in 24 cycles — it abstains whenever the last compile
     * probe failed, and 17 of its 19 interval elapses abstained for exactly that reason — so the
     * repair was reached only by the halt-edge pre-halt check, seven seconds before the run ended.
     * The loop had diagnosed the defect itself 27 minutes earlier and said so 51 times.
     *
     * <p><b>The abstention it was sitting behind is the wrong guard for it.</b> That guard exists
     * to avoid spending {@code mvn package} on a build certain to fail. This repair spends a
     * directory listing, a manifest read and one file write, and is valid on a tree that does not
     * compile at all — writing an entry-point declaration says nothing about whether the Java
     * currently builds.
     *
     * <p>Idempotent and self-gating: abstains when there is no archive, when the archive already
     * declares an entry point, when the sources name no sole entry point (a library owes none),
     * and when the repair is already written and awaiting a rebuild. Reads the pom and the build
     * output from DISK rather than from a cycle-start view, so it cannot re-raise against stale
     * state the way {@code t4cz-stale-view-reraise} records for the sibling requirement.
     *
     * @return {@code true} when a repair was just written
     */
    public boolean declareEntryPointIfArchiveCannotRun() {
        return declareEntryPointIfArchiveCannotRun("pre-cycle");
    }

    public boolean declareEntryPointIfArchiveCannotRun(String cycleId) {
        if (!enabled || !buildExecutor.isEnabled()) return false;
        return declareEntryPointIfArchiveCannotRun(liveTree(), cycleId, false);
    }

    private boolean declareEntryPointIfArchiveCannotRun(Path tree, String cycleId, boolean candidate) {
        if (tree == null) return false;
        // T4-CQ: the build file of a project the operator has protected is not the loop's to edit.
        if (protectedPaths != null && protectedPaths.isProtected("pom.xml")) return false;
        if (stagedPomRepair != null && !candidate) {
            var proposal = RunnableJarGuarantee.proposeRepair(tree);
            if (proposal.isEmpty() || !stagedPomRepair.apply(tree, proposal.get(), cycleId, "archive-entry-point",
                    packageCommand, workspace -> passesStagedPackaging(workspace, cycleId)
                            && RunnableJarGuarantee.builtRunnableArchive(workspace))) return false;
        } else if (!candidate || !RunnableJarGuarantee.repairOnDisk(tree)) {
            // T4-MH: the live tree gets the repair only staged; a disposable candidate tree is repaired in place.
            return false;
        }
        log.info("T4-DO: the packaged artifact could not run — declared its entry point "
                + "deterministically from the project's own sources");
        return true;
    }

    private boolean passesStagedPackaging(Path workspace, String cycleId) {
        return measure(workspace, cycleId, null) instanceof VerificationCapability.Passed;
    }

    BuildOutcome verifyQuarantineIn(Path tree, String cycleId) {
        return isLive() && measure(tree, cycleId, null) instanceof VerificationCapability.Passed
                ? new BuildOutcome(BuildResult.COMPILE_OK, "", 0, packageCommand, cycleId) : null;
    }

    /** Proposes and tests the closure dependency repair with the package command before replacing the POM. */
    public boolean repairTestDependency(String cycleId) {
        if (stagedPomRepair == null || !isLive()) return false;
        var root = buildExecutor.resolveWorkingDir(fileBasePath);
        if (root == null) return false;
        var tree = Path.of(root).toAbsolutePath().normalize();
        var pom = tree.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) return false;
        try {
            String before = Files.readString(pom);
            var after = TestDependencyEnsurer.injectTestStarterIfNeeded(before);
            if (after.isEmpty()) return false;
            return stagedPomRepair.apply(tree, new StagedPomRepair.Proposal(pom, before, after.get()), cycleId,
                    "test-dependency-steering", packageCommand, workspace -> passesStagedPackaging(workspace, cycleId));
        } catch (IOException e) {
            log.debug("Skipping staged closure dependency proposal: {}", e.toString());
            return false;
        }
    }

    /**
     * T4-DW: whether the project's archive entry point is now declared — the evidence that retires
     * the boot gate's archive-entry-point item. Same project root the repair above writes to.
     * False whenever it cannot be established, including a disabled gate.
     */
    public boolean archiveEntryPointDeclared() {
        if (!enabled || !buildExecutor.isEnabled()) return false;
        String projectRoot = buildExecutor.resolveWorkingDir(fileBasePath);
        return projectRoot != null && RunnableJarGuarantee.entryPointDeclared(java.nio.file.Path.of(projectRoot));
    }

    private PackageObservation repairAndMeasure(Path tree, String cycleId, CapabilityRunner.Scope scope, boolean allowRepair) {
        if (!isLive() || tree == null) return new PackageObservation(BuildResult.SKIPPED, Optional.empty(), false);
        // T4-DO (routing, 2026-09-21): the deterministic packaging repair is applied HERE, in the
        // one place that builds, so the repaired pom is consumed by the build that follows on the
        // very next line.
        //
        // It sat at the CLOSURE edge for a month instead — both call sites inside
        // autoCompleteRootIfSatisfied — and a run whose artifact cannot run is precisely the run
        // that stalls before closure: run 2026-09-21_00-32-59 refused on the boot gate five times
        // with closure_attempts=0 and this repair firing zero times. Routing it to the boot gate's
        // own detection point fixed the reachability and bought a new problem: the self-check
        // packages and THEN boots, so a repair written at the boot gate lands seconds after a
        // build and waits a whole self-check interval (4 cycles) for the next one. Asked before
        // the build instead, the same cycle that detects it also observes the fix.
        //
        // The jar it inspects is the PREVIOUS build's, which is the same authority argument as
        // everywhere else in RunnableJarGuarantee: the jar answers "can this be launched", and no
        // list of build-plugin names is consulted. It abstains when there is no jar, when the jar
        // already declares an entry point, when the sources name no sole entry point (a library
        // owes none), and when the repair is already written and awaiting this very build.
        //
        // Deliberately BEFORE the build rather than inside it: verifyDeclaredEntryPointExists()
        // below then checks the repair's own declaration against the build output, which is the
        // guard false completion #2 produced (an entry point pinned to a nonexistent class, the
        // manifest written unverified, ClassNotFoundException at launch). A repair that built its
        // own artifact would certify itself and step around exactly that check.
        boolean candidate = !tree.equals(liveTree());
        boolean repairedInput = allowRepair && declareEntryPointIfArchiveCannotRun(tree, cycleId, candidate);
        if (repairedInput) {
            log.debug("T4-DO: the repair above was applied immediately before this build, "
                    + "so this build consumes it");
        }

        // T4-BW's injection-wiring check is deliberately NOT part of this verdict — see
        // predictedStartupWiringFailure(). What is measured here is a fact about the archive;
        // that check is a PREDICTION about starting it, and the boot gate measures the same
        // thing by starting it for real.
        return switch (measure(tree, cycleId, scope)) {
            case VerificationCapability.Passed passed -> {
                if (allowRepair) reportBuildSucceeded(cycleId);
                yield new PackageObservation(BuildResult.COMPILE_OK, Optional.empty(), repairedInput);
            }
            case VerificationCapability.Failed failed -> {
                if (allowRepair && failed.builds()) reportBuildSucceeded(cycleId);
                yield new PackageObservation(failed.builds() ? BuildResult.COMPILE_OK : BuildResult.COMPILE_ERROR,
                        Optional.of(failed.reason()), repairedInput, failed.files());
            }
            case VerificationCapability.NotMeasured unmeasured -> {
                log.info("T4-AN-8: packaging not measured: {}", unmeasured.why());
                yield new PackageObservation(BuildResult.SKIPPED, Optional.empty(), repairedInput);
            }
        };
    }

    private VerificationCapability.Answer measure(Path tree, String cycleId, CapabilityRunner.Scope scope) {
        var request = new VerificationCapability.Request(VerificationCapability.Check.PACKAGE, tree.toString(), cycleId);
        var asked = scope == null ? CapabilityRunner.unrecorded() : runner;
        var result = asked.run(verifier, request, scope == null ? new CapabilityRunner.Scope(cycleId, List.of()) : scope,
                answer -> !(answer instanceof VerificationCapability.NotMeasured));
        return switch (result) {
            case CapabilityResult.Success<VerificationCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<VerificationCapability.Answer> failure ->
                    new VerificationCapability.NotMeasured(failure.explanation());
        };
    }

    /**
     * Evasion #4 — false completion #3 (field run 13, 2026-07-04): packaging and both compile
     * gates passed while the artifact could not START — the last merged mutation full-rewrote a
     * service class dropping its container marker annotation while a controller still injected
     * it, so context refresh fails before a single request is served. Compilation never needs
     * the marker; the container's resolution rules do, and those are statically provable:
     * {@link com.walpro.autobuilder.structure.InjectionWiringQuery} checks every
     * injection point whose dependency type is project-declared against the bean sources.
     * Execution-free by design (this is NOT a boot gate). Self-gated: marker-free projects get
     * no opinion. Best-effort like the rest of the gate: unreadable sources = no answer,
     * never a block.
     *
     * <p><b>T4-CX: this is a PREDICTION, and it now runs AFTER the gate that measures the same
     * thing.</b> It used to be the last step of {@link #verifyPackageable}, so a predicted startup
     * failure blocked closure before anything tried to boot. In run {@code 2026-07-27_22-48-26}
     * that cost the run its last requirement: packaging passed four times, this check blocked
     * closure each time, the boot gate therefore ran <b>zero</b> times, the criterion probes that
     * ride it never executed, and a criterion the evaluator had wrongly passed
     * ({@code POST /members returns HTTP 400}) shipped unverified — the single miss in a 22/23 run.
     * The check was CORRECT (verified afterwards: {@code unresolvedInjections} reports 0 on the
     * repaired tree), so this is not about accuracy. It is about a static forecast standing in
     * front of a live measurement of the same property, which the boot gate makes with the
     * process's own console output attached.
     *
     * <p>Kept, not deleted: the boot gate abstains when it is disabled, when there is no packaged
     * artifact, or when the artifact predates the sources, and on those paths this remains the
     * only thing standing between a context-refresh failure and a completed root.
     */
    public Optional<String> predictedStartupWiringFailure() {
        return verifyInjectionWiring();
    }

    private Optional<String> verifyInjectionWiring() {
        try {
            java.nio.file.Path sourceRoot = java.nio.file.Path.of(buildExecutor.resolveWorkingDir(fileBasePath))
                    .resolve("src/main/java");
            if (!java.nio.file.Files.isDirectory(sourceRoot)) return Optional.empty();
            java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
            try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(sourceRoot)) {
                for (java.nio.file.Path p : walk.filter(f -> f.toString().endsWith(".java"))
                        .filter(java.nio.file.Files::isRegularFile).toList()) {
                    sources.put(sourceRoot.relativize(p).toString(), java.nio.file.Files.readString(p));
                }
            }
            var unresolved = com.walpro.autobuilder.structure.InjectionWiringQuery
                    .unresolvedInjections(sources);
            if (unresolved.isEmpty()) return Optional.empty();
            String details = unresolved.stream()
                    .limit(3)
                    .map(com.walpro.autobuilder.structure.InjectionWiringQuery.UnresolvedInjection::describe)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("");
            String failure = "packaging succeeded but the artifact cannot start: " + details
                    + " — give the injected type a container marker annotation (or declare a factory"
                    + " method providing it) so the dependency resolves at startup";
            log.warn("T4-BW: {}", failure);
            return Optional.of(failure);
        } catch (Exception e) {
            log.debug("T4-BW: injection-wiring check skipped ({})", e.getMessage());
            return Optional.empty();
        }
    }


}
