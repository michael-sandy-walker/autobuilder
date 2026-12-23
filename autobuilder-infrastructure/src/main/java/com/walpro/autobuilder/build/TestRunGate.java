package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.build.CandidateSuite;
import com.walpro.autobuilder.run.build.TestRunReport;
import com.walpro.autobuilder.run.build.TreeTestMeasure;
/**
 * T4-AN-2: test-run gate at the completion edge. Compile probes prove the code builds; the
 * T4-AN-8 package gate proves it assembles into a startable artifact; neither proves the
 * artifact's own tests pass. Ground truth (2026-06-12, the first verified-packageable
 * GOAL_FULFILLED artifact): its 4 test files compiled clean and 7+ of their tests FAILED at
 * runtime — invisible to every per-cycle mechanism, because tests are written but never run.
 *
 * <p>Same cost discipline as the package gate: runs ONCE per completion claim, never per-cycle.
 * Failure returns a blocker summary naming the failing tests; the caller injects it as a work
 * item and refuses completion — the 8-refusal package-gate convergence of 2026-06-12 17:06→18:00
 * is the field precedent that the loop can work such a gate to green.
 *
 * <p>The run itself is the verifier's ({@link TreeVerification}; the built-in one uses {@link SuiteRunner}). This
 * gate decides which tests are in the tree and which services stand beside it, keeps the tree's last result, and
 * compares a candidate with it.
 *
 * <p>Abstains (empty result) on: gate or build executor disabled, no tests present in the
 * project ("no tests to run" is not a failure — smoke-test authoring is separate work), and
 * a run that was not measured (no answer is never treated as failure).
 *
 * <p><b>T4-AN-2b (2026-06-22): unenforced-test-requirement guard.</b> The abstain-on-no-tests
 * rule above is correct only when tests are <i>optional</i>. When the goal itself requires
 * automated tests, their absence is not a non-event — {@code mvn test} then succeeds
 * <i>vacuously</i> (nothing to run) and a test-required goal reaches GOAL_FULFILLED with zero
 * tests written (observed 2026-06-22: a run fulfilled the "provide tests for every endpoint" seed
 * with a real main artifact but 0 test files). When the caller signals {@code testsRequired}, the
 * gate treats missing test sources as a completion blocker. The discriminator is the presence of
 * test sources on disk (deterministic, no test-runner-output parsing); the requirement itself is
 * read from the goal spec via {@link com.walpro.autobuilder.run.build.TestRequirement#statedIn(String)} using the generic notion of a
 * "test" (no test-framework names — those are ecosystem data, not framework vocabulary).
 */
@Slf4j
@Component
@com.walpro.autobuilder.platform.StateHolder(
        value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "when the last test run started, to tell its reports from earlier ones")
public class TestRunGate {

    /** T6-T: the blocker of the last run, for a reader that finds no per-test report (the tests never ran). */
    private volatile String lastBlocker;

    private final boolean enabled;
    private final String testCommand;
    private final BuildExecutor buildExecutor;
    private final TreeVerification verification;

    /** T4-EN/T4-EO: the services the operator said yes to; absent, or nothing said yes to, a test run is as before. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.port.ServiceStarter serviceContainers;

    /** T4-EK: tests kept in the project's meta, placed in the tree around a run; absent, a run is as before. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ClaimTests claimTests;
    /** What the last run had placed -- taken out of the tree again, kept to quote a failing one to its repairer. */
    private ClaimTests.Placed claimTestsOfLastRun = ClaimTests.Placed.none();

    /** How much of a failing claim test is quoted: it is not in the tree, so whoever repairs the code cannot open it. */
    static final int CLAIM_TEST_QUOTE_CHARS = 1500;
    static final int MAX_CLAIM_TESTS_QUOTED = 3;

    /**
     * The sources of the failing tests that are kept outside the tree, in words for the blocker; empty when none of
     * the failing tests is one of them.
     */
    String failingClaimTests() {
        if (claimTestsOfLastRun.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int quoted = 0;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String failing : freshReport().map(TestRunGate::failingNames).orElse(Set.of())) {
            String cls = failing.contains(".") ? failing.substring(0, failing.lastIndexOf('.')) : failing;
            cls = cls.contains(".") ? cls.substring(cls.lastIndexOf('.') + 1) : cls;
            String source = claimTestsOfLastRun.source(cls);
            if (source == null || !seen.add(cls) || quoted++ >= MAX_CLAIM_TESTS_QUOTED) continue;
            sb.append("; ").append(cls).append(" is a check kept beside the project's criteria, not in its tree -- it reads: ")
                    .append(source.length() <= CLAIM_TEST_QUOTE_CHARS ? source.strip()
                            : source.substring(0, CLAIM_TEST_QUOTE_CHARS).strip() + " ...");
        }
        return sb.toString();
    }

    @Value("${file.base-path}")
    @Setter
    private String fileBasePath;

    /** T5-N: optional behaviour trace — emits {@code build_fix_attempt} with source {@code test-gate}. */
    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T4-CQ: the run's ledger of values the code was observed to return; optional in narrow tests. */
    @Setter
    @Autowired(required = false)
    private ObservedBehaviour observedBehaviour;

    /**
     * T4-DY: where the same failing tests are reported as stuck. A provider: the stuck layer reads this
     * gate for the failing test its execution trace re-runs, so it cannot be injected directly.
     */
    @Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.walpro.autobuilder.build.StuckReporter> stuckLayer;

    /** T6-U: writes the tests derived from the requirements back before each run; optional in narrow tests. */
    @Setter
    @org.springframework.context.annotation.Lazy
    @Autowired(required = false)
    private DerivedTestAuthority derivedTestAuthority;

    @Setter
    @Autowired
    private StagedTestTree stagedTests;

    /** T4-DY: the failing sets of this run's test runs, judged by the one recurrence rule. */
    private final com.walpro.autobuilder.run.Recurrence failingSets =
            com.walpro.autobuilder.run.Recurrence.ofThisRun();

    /** At most this many failing tests name a stuck signature; the rest are counted. */
    static final int SIGNATURE_TESTS = 5;

    /**
     * The failing set as a stable signature: each test by class, method and invocation index -- never the
     * parameter types or the message, which vary between runs of the same failure -- sorted, so the same
     * set always reads the same. Empty when nothing failed.
     */
    static Optional<String> failingSignature(TestRunReport report) {
        if (report == null || report.failing().isEmpty()) return Optional.empty();
        List<String> names = report.failing().stream()
                .map(f -> f.className().substring(f.className().lastIndexOf('.') + 1) + "."
                        + f.method().replaceFirst("\\(.*\\)(?=\\[\\d+]$|$)", ""))
                .distinct().sorted().toList();
        String shown = String.join(", ", names.subList(0, Math.min(SIGNATURE_TESTS, names.size())));
        int more = names.size() - SIGNATURE_TESTS;
        return Optional.of("the same tests keep failing: " + shown + (more > 0 ? " and " + more + " more" : ""));
    }

    /** One line per failing test: its row when it is one invocation, and its message. */
    static List<String> failingDetail(TestRunReport report) {
        List<String> out = new ArrayList<>();
        for (TestRunReport.Failure f : report.failing()) {
            String line = f.className().substring(f.className().lastIndexOf('.') + 1) + "." + f.method()
                    + (f.input() == null ? "" : " -- " + ParameterizedCaseInput.LABEL + crop(f.input(), SuiteRunner.MAX_INPUT_LENGTH))
                    + " -- " + crop(f.message() == null ? "" : f.message(), SuiteRunner.MAX_CAUSE_LENGTH);
            out.add(line);
        }
        return out;
    }

    /** The last suite run in a copy of the published tree, with the inputs it ran on. */
    private volatile RestoredSuite restoredSuite;

    private record RestoredSuite(Path live, CandidateRun run) {}

    /** @param compiled whether the tests compiled, as far as the run could tell */
    private record CandidateRun(CandidateSuite suite, ClaimTests.Placed claims, boolean compiled) {
        private CandidateRun(CandidateSuite suite) {
            this(suite, ClaimTests.Placed.none(), true);
        }
    }

    /**
     * The last run's per-test report while it still describes the tree: valid while the published inputs match the
     * digests it ran on.
     */
    public Optional<TestRunReport> freshReport() {
        var restored = restoredSuite;
        if (restored == null) return Optional.empty();
        var suite = restored.run().suite();
        return matchesRestoredInputs(restored.live(), suite) ? suite.report() : Optional.empty();
    }

    /** T4-CQ: whether a closure check can take this gate's verdict -- it abstains when off. */
    public boolean isLive() {
        return enabled && buildExecutor.isEnabled();
    }

    @Autowired
    public TestRunGate(
            // Whether the project's own tests are run (after a merge and at the completion edge).
            @Value("${autobuilder.build.test-gate.enabled:true}") boolean enabled,
            // The command that runs the target project's tests; named in the record of a repair it proved.
            @Value("${autobuilder.build.test-gate.command:mvn test}") String testCommand,
            BuildExecutor buildExecutor, TreeVerification verification) {
        this.enabled = enabled;
        this.testCommand = testCommand;
        this.buildExecutor = buildExecutor;
        this.verification = verification;
    }

    /** With the built-in verifier and nothing recorded, for tests. */
    public TestRunGate(boolean enabled, String testCommand, BuildExecutor buildExecutor) {
        this(enabled, testCommand, buildExecutor, new TreeVerification(
                new BuiltInVerifier("", "", buildExecutor, null, new SuiteRunner(testCommand, buildExecutor)),
                CapabilityRunner.unrecorded()));
    }

    /** Why the tests check may not be asked although it is switched on; empty when it may. */
    public Optional<String> withheld() {
        return isLive() ? verification.withheld() : Optional.empty();
    }

    /**
     * Runs the test command once. Returns a short failure summary naming failing tests when
     * the suite fails (→ caller refuses completion and injects it as a work item), or empty
     * when the suite passes, the project has no tests, or no answer could be obtained.
     */
    public Optional<String> verifyTestsPass(String cycleId) {
        return verifyTestsPass(cycleId, false);
    }

    /**
     * As {@link #verifyTestsPass(String)}, but when {@code testsRequired} is true the absence of
     * any test sources is itself a blocker (the goal asked for tests; none were authored), instead
     * of the vacuous {@code mvn test} success that would otherwise let completion through.
     */
    public Optional<String> verifyTestsPass(String cycleId, boolean testsRequired) {
        return measureTree(cycleId, null, testsRequired);
    }

    /** @param scope what the run is an attempt for; null when nothing rests on it */
    private Optional<String> measureTree(String cycleId, CapabilityRunner.Scope scope, boolean testsRequired) {
        if (!enabled || !buildExecutor.isEnabled()) {
            return Optional.empty();
        }
        restoredSuite = null;
        // T6-U: the tests written from the requirements are the framework's; the suite never runs without them.
        // T4-MH: they reach a tree only through the staged restoration (there is no direct writer into output/).
        if (derivedTestAuthority != null && stagedTests != null) {
            var repairFailure = verifyDerivedRestoration(cycleId, scope, testsRequired);
            if (repairFailure.isPresent()) {
                lastRunTimedOut = false;
                lastRunDidNotCompile = false;
                lastUncompiled = null;
                claimTestsOfLastRun = ClaimTests.Placed.none();
                lastBlocker = repairFailure.get();
                return repairFailure;
            }
            var restored = restoredSuite;
            if (restored != null) return recordIsolatedSuite(cycleId, restored);
        }
        return verifyPublishedSuiteInCopy(cycleId, scope, testsRequired);
    }

    private void logTestRun(String cycleId, BuildOutcome outcome) {
        log.info("T4-AN-2: test gate result={} (durationMs={})", outcome.result(), outcome.durationMs());
        if (behaviourLogger != null) {
            behaviourLogger.buildFixAttempt(cycleId, "test-gate", 0, null, null,
                    null, List.of(), outcome.result().name(), outcome.durationMs());
        }
    }

    private void recordPassingSuite(String cycleId) {
        if (stuckLayer == null) return;
        var layer = stuckLayer.getIfAvailable();
        if (layer != null) {
            layer.buildSucceeded(cycleId);   // T1-HD: the tests ran, so the merged code built
            layer.testsPassed(cycleId);
        }
    }

    private void observeFailingSuite(Path live) {
        // T4-DY: the same failing tests, run after run, are a stuck case of their own -- judged by
        // ratios over this run, never by a fixed count.
        if (stuckLayer != null) {
            var layer = stuckLayer.getIfAvailable();
            if (layer != null) {
                freshReport().ifPresent(r -> {
                    Optional<String> sig = failingSignature(r);
                    if (failingSets.observe(sig.orElse(null))) {
                        layer.report(com.walpro.autobuilder.run.StuckObservation.Source.TEST_FAILURES,
                                sig.get(), failingDetail(r));
                    }
                });
            }
        }
        if (observedBehaviour != null) {
            freshReport().ifPresent(r -> observedBehaviour.observe(r.failing(), ObservedBehaviour.mainDigestOnDisk(live)));
        }
    }

    private Optional<String> recordIsolatedSuite(String cycleId, RestoredSuite restored) {
        var run = restored.run();
        var suite = run.suite();
        lastRunTimedOut = suite.build().result() == BuildResult.TIMEOUT;
        lastRunDidNotCompile = !run.compiled();
        lastUncompiled = lastRunDidNotCompile ? suite.uncompiled() : null;
        claimTestsOfLastRun = run.claims();
        logTestRun(cycleId, suite.build());
        if (suite.blocker().isEmpty()) {
            lastBlocker = null;
            if (suite.build().result() == BuildResult.COMPILE_OK) recordPassingSuite(cycleId);
            return Optional.empty();
        }
        observeFailingSuite(restored.live());
        String summary = suite.blocker().orElseThrow() + failingClaimTests();
        lastBlocker = summary;
        return Optional.of(summary);
    }

    private Optional<String> verifyPublishedSuiteInCopy(String cycleId, CapabilityRunner.Scope scope, boolean testsRequired) {
        var live = Path.of(buildExecutor.resolveWorkingDir(fileBasePath)).toAbsolutePath().normalize();
        try (var workspace = CompileProbeWorkspace.copy(Path.of(fileBasePath), live)) {
            workspace.clearBuildOutputs(stagedTests.roles());
            var run = runRestoredCandidate(workspace.directory(), cycleId, scope, testsRequired, stagedTests.roles());
            if (run.suite().build().result() != BuildResult.SKIPPED && !matchesRestoredInputs(live, run.suite())) {
                lastBlocker = "The test run could not be tied to the published inputs";
                return Optional.of(lastBlocker);
            }
            var measured = new RestoredSuite(live, run);
            restoredSuite = measured;
            return recordIsolatedSuite(cycleId, measured);
        } catch (java.io.IOException e) {
            lastBlocker = "The published suite could not be isolated: " + e.getMessage();
            return Optional.of(lastBlocker);
        }
    }

    private Optional<String> verifyDerivedRestoration(String cycleId, CapabilityRunner.Scope scope, boolean testsRequired) {
        var live = Path.of(buildExecutor.resolveWorkingDir(fileBasePath)).toAbsolutePath().normalize();
        var stagedRun = new java.util.concurrent.atomic.AtomicReference<CandidateRun>();
        try {
            boolean verified = stagedTests.verifyAndPublish(live, cycleId, "derived-test-restoration",
                    derivedTestAuthority::restoreInto, tree -> {
                        var run = runRestoredCandidate(tree, cycleId, scope, testsRequired, stagedTests.roles());
                        stagedRun.set(run);
                        var suite = run.suite();
                        if (suite.verifiedInputs().isEmpty()) return null;
                        // A fresh test report proves compilation even when the restored test refutes the code.
                        return suite.build().result() == BuildResult.COMPILE_OK
                                || suite.build().result() == BuildResult.COMPILE_ERROR && suite.report().isPresent()
                                ? suite.build() : null;
                    }, tree -> {});
            if (verified) {
                var run = stagedRun.get();
                if (run == null) return Optional.empty(); // there was nothing to restore
                if (!matchesRestoredInputs(live, run.suite())) {
                    return Optional.of("The published test inputs changed after derived-test restoration");
                }
                restoredSuite = new RestoredSuite(live, run);
                return Optional.empty();
            }
        } catch (java.io.IOException | RuntimeException e) {
            log.warn("Could not verify or publish derived-test restoration: {}", e.toString());
        }
        return Optional.ofNullable(stagedRun.get()).flatMap(run -> run.suite().blocker())
                .or(() -> Optional.of("The required derived tests could not be restored and verified"));
    }

    private boolean matchesRestoredInputs(Path live, CandidateSuite suite) {
        return !suite.verifiedInputs().isEmpty()
                && suite.verifiedInputs().equals(candidateInputDigests(live, stagedTests.roles()));
    }

    /**
     * Measures an isolated candidate without replacing the live suite's last observation.
     * Callers can compare the returned report with the current tree baseline. The candidate's acceptance rests on
     * it: the run is an attempt for {@code scope}'s goal.
     */
    public CandidateSuite runOnCandidate(Path tree, CapabilityRunner.Scope scope, boolean testsRequired) {
        return runOnCandidate(tree, scope, testsRequired, null);
    }

    /** Records the inputs actually visible to the test command, including any placed test sources. */
    public CandidateSuite runOnCandidate(Path tree, CapabilityRunner.Scope scope, boolean testsRequired,
                                         FileRoleClassifier roles) {
        if (!isLive()) {
            return CandidateSuite.abstained("test gate disabled");
        }
        Path root = tree.toAbsolutePath().normalize();
        try {
            if (derivedTestAuthority != null) derivedTestAuthority.restoreInto(root);
        } catch (UnsupportedOperationException | java.io.UncheckedIOException e) {
            return CandidateSuite.abstained(e.getMessage());
        }
        return runRestoredCandidate(root, scope.cycle(), scope, testsRequired, roles).suite();
    }

    private CandidateRun runRestoredCandidate(Path root, String cycleId, CapabilityRunner.Scope scope, boolean testsRequired,
                                               FileRoleClassifier roles) {
        if (testsRequired && !testSourcesPresent(root)) {
            return new CandidateRun(new CandidateSuite(BuildOutcome.skipped("required test sources absent"), Optional.empty(),
                    Optional.of("the goal requires automated tests but none were authored"), Set.of()));
        }

        long startedAt = System.nanoTime();
        VerificationCapability.Answer answer;
        ClaimTests.Placed claims;
        Map<String, String> verifiedInputs = Map.of();
        Map<String, String> placedInputs = Map.of();
        try (var services = serviceContainers == null ? com.walpro.autobuilder.port.ServiceStarter.Running.none()
                : serviceContainers.startFresh(root)) {
            if (services.failed()) {
                return new CandidateRun(CandidateSuite.abstained("required services unavailable"));
            }
            try (ClaimTests.Placed placed = claimTests == null ? ClaimTests.Placed.none()
                    : claimTests.placeBesideCandidate(root)) {
                var inputs = candidateInputDigests(root, roles);
                var request = VerificationCapability.Request.tests(root.toString(), cycleId);
                answer = scope == null ? verification.look(request) : verification.decide(request, scope);
                claims = placed;
                if (!inputs.isEmpty() && inputs.equals(candidateInputDigests(root, roles))) {
                    var persistent = new java.util.TreeMap<>(inputs);
                    var temporary = new java.util.TreeMap<String, String>();
                    for (String path : placed.relativePaths(root)) {
                        var digest = persistent.remove(path);
                        if (digest != null) temporary.put(path, digest);
                    }
                    verifiedInputs = persistent;
                    placedInputs = temporary;
                }
            }
        }
        var suite = suiteOf(answer, root, cycleId, (System.nanoTime() - startedAt) / 1_000_000L).withInputs(verifiedInputs, placedInputs);
        return new CandidateRun(suite, claims, !(answer instanceof VerificationCapability.Failed failed) || failed.builds());
    }

    /** The verifier's answer as the suite the evaluation, the baseline and the records read. */
    private CandidateSuite suiteOf(VerificationCapability.Answer answer, Path root, String cycleId, long tookMs) {
        return switch (answer) {
            case VerificationCapability.Passed passed -> new CandidateSuite(
                    new BuildOutcome(BuildResult.COMPILE_OK, "", tookMs, testCommand, cycleId),
                    SurefireReports.ofSuite(passed.seen().suite()), Optional.empty(), Set.of());
            case VerificationCapability.Failed failed -> {
                var suite = failed.seen().suite();
                var result = suite.run() == VerificationCapability.Suite.Run.UNFINISHED ? BuildResult.TIMEOUT
                        : BuildResult.COMPILE_ERROR;
                var uncompiled = failed.builds() ? null : uncompiledFiles(failed.files(), root.toString());
                yield new CandidateSuite(new BuildOutcome(result, failed.reason(), tookMs, testCommand, cycleId, failed.files()),
                        SurefireReports.ofSuite(suite), Optional.of(failed.reason()), uncompiled == null ? Set.of() : uncompiled);
            }
            case VerificationCapability.NotMeasured unmeasured -> {
                log.info("T4-AN-2: tests not measured: {}", unmeasured.why());
                yield CandidateSuite.abstained(unmeasured.why());
            }
        };
    }

    private Map<String, String> candidateInputDigests(Path root, FileRoleClassifier roles) {
        if (roles == null) return Map.of();
        try {
            return CompileProbeWorkspace.inputDigests(root, roles);
        } catch (java.io.IOException e) {
            log.warn("Could not verify candidate suite inputs: {}", e.toString());
            return Map.of();
        }
    }

    /**
     * T6-T: the failing tests ({@code Class.method}) of the tree as merged, and of the last candidate run;
     * null while unknown. The tree's set is the regression baseline: a candidate failing more tests than
     * the tree does makes the operator's suite worse (TestRegressionHeuristic).
     */
    private volatile Set<String> treeFailing;

    /** Whether the last objective line logged said the suite passes on the tree; null before any. */
    private volatile Boolean objectiveLogged;

    /**
     * T6-T: the tree's failing tests, as the one place they change -- logging the objective's state when it changes, in
     * one wording a run's harness reads at its end: a run that ends with the suite passing on its own tree but the
     * root not closed is "objective-met", not just "deadline" (rule-extraction run 2026-10-18_19-33-28; the user:
     * "call it what it is").
     */
    private void setTreeFailing(Set<String> failing) {
        treeFailing = failing;
        if (failing != null) logObjective(failing.isEmpty(), failing.size() + " test(s) fail on the tree as merged");
    }

    private void logObjective(boolean met, String whyNot) {
        if (objectiveLogged != null && objectiveLogged == met) return;
        objectiveLogged = met;
        if (met) log.info("T6-T: OBJECTIVE MET -- the whole suite passes on the tree as merged");
        else log.info("T6-T: OBJECTIVE NOT MET -- {}", whyNot);
    }
    private volatile Set<String> candidateFailing;

    /** The failing tests of {@code report}, one name per test ({@code Class.method}). */
    public static Set<String> failingNames(TestRunReport report) {
        Set<String> out = new java.util.TreeSet<>();
        if (report == null || report.failing() == null) return out;
        for (TestRunReport.Failure f : report.failing()) {
            String cls = f.className() == null ? "" : f.className().substring(f.className().lastIndexOf('.') + 1);
            out.add(cls + "." + f.method());
        }
        return out;
    }

    /** The tree's tests did not compile at its last run: any candidate whose tests run is better. */
    private volatile boolean treeNotCompiling;
    /** T6-T: the test files that did not compile -- in the tree as merged, the last run, the last candidate; null while unknown. */
    private volatile Set<String> treeUncompiled;
    private volatile Set<String> lastUncompiled;
    private volatile Set<String> candidateUncompiled;
    /** Whether this gate's last run ended with the tests not compiling (no report). */
    private volatile boolean lastRunDidNotCompile;
    /** T6-T: whether this gate's last run was cut at the timeout -- its reports are a part of the suite, never the suite. */
    private volatile boolean lastRunTimedOut;

    /** Whether the last run was cut at the timeout (a test hangs or loops). */
    public boolean lastRunTimedOut() {
        return lastRunTimedOut;
    }

    /** A run of the tree as merged (not a candidate): its failing tests are now the baseline. */
    public void treeRan(TestRunReport report) {
        if (report != null) {
            setTreeFailing(failingNames(report));
            treeNotCompiling = false;
            treeUncompiled = null;
        }
    }

    /**
     * T6-T: runs the suite on the tree as merged (no candidate on disk) and records what it found as the
     * baseline -- its failing tests, or that its tests do not compile. The result is the gate's blocker.
     */
    public Optional<String> runOnTree(String cycleId, boolean testsRequired) {
        return runOnTree(cycleId, null, testsRequired);
    }

    /** As {@link #runOnTree}, for a closure that rests on the answer: an attempt for {@code scope}'s goal. */
    public Optional<String> runForClosure(CapabilityRunner.Scope scope, boolean testsRequired) {
        return runOnTree(scope.cycle(), scope, testsRequired);
    }

    private Optional<String> runOnTree(String cycleId, CapabilityRunner.Scope scope, boolean testsRequired) {
        Optional<String> blocker = measureTree(cycleId, scope, testsRequired);
        Optional<TestRunReport> report = freshReport();
        if (report.isPresent()) {
            treeRan(report.get());
        } else if (lastRunDidNotCompile) {
            setTreeFailing(null);
            logObjective(false, "the tests do not compile on the tree as merged");
            treeNotCompiling = true;
            treeUncompiled = lastUncompiled;
        } else if (lastRunTimedOut) {
            setTreeFailing(null);       // a tree whose suite hangs has no baseline to be compared with
            logObjective(false, "the suite did not finish on the tree as merged");
            treeNotCompiling = false;
        }
        return blocker;
    }

    /** What the gate knows of the tree's tests. */
    public enum TreeTests { UNKNOWN, NOT_COMPILING, RAN }

    public TreeTests treeTests() {
        if (treeNotCompiling) return TreeTests.NOT_COMPILING;
        return treeFailing == null ? TreeTests.UNKNOWN : TreeTests.RAN;
    }

    /**
     * T6-T: the tree's suite as a measure a checkpoint, a snapshot and the preserve can rank by; null while
     * unknown, and on a target whose suite is not the operator's authority (nothing to rank by there).
     */
    public TreeTestMeasure treeMeasure() {
        if (!isLive()) return null;
        if (treeNotCompiling) {
            Set<String> files = treeUncompiled;
            return files == null ? null : new TreeTestMeasure(false, files.size());
        }
        Set<String> failing = treeFailing;
        return failing == null ? null : new TreeTestMeasure(true, failing.size());
    }

    /**
     * T6-T: the tree on disk was replaced by a rewind; what was known of the one before says nothing about it.
     * Unknown, the next evolution runs the suite on the restored tree before any candidate (EvolutionBriefing).
     */
    public void forgetTree() {
        setTreeFailing(null);
        treeNotCompiling = false;
        treeUncompiled = null;
        candidateFailing = null;
        candidateUncompiled = null;
    }

    /**
     * T6-T: a candidate's suite against the tree's. BETTER: the tree's tests did not compile and the candidate's
     * ran, or fewer fail and none that passed breaks; WORSE: more fail; SAME: as many, or a trade; UNKNOWN: the
     * tree's state is not known.
     */
    public record Delta(String verdict, int candidateFailing, Integer treeFailing, int newlyFailing, int newlyPassing,
                        boolean byCompilation, List<String> stillUncompiled) {
        public Delta(String verdict, int candidateFailing, Integer treeFailing, int newlyFailing, int newlyPassing) {
            this(verdict, candidateFailing, treeFailing, newlyFailing, newlyPassing, false, List.of());
        }

        Delta(String verdict, int candidateFailing, Integer treeFailing, int newlyFailing, int newlyPassing,
              boolean byCompilation) {
            this(verdict, candidateFailing, treeFailing, newlyFailing, newlyPassing, byCompilation, List.of());
        }

        public boolean better() { return "BETTER".equals(verdict); }

        /** Fewer tests fail with the candidate than without it -- whether or not one of them newly fails. */
        public boolean fewerFailing() { return treeFailing != null && candidateFailing < treeFailing; }

        public String describe() {
            if (byCompilation) {
                return newlyPassing + " test file(s) that did not compile do now; " + candidateFailing
                        + " still do not (" + String.join(", ", stillUncompiled.stream()
                                .map(f -> f.substring(f.lastIndexOf('/') + 1)).toList()) + ")";
            }
            return treeFailing == null
                    ? candidateFailing + " test(s) fail with it; without it the tests do not compile"
                    : candidateFailing + " test(s) fail with it, " + treeFailing + " without it ("
                            + newlyPassing + " newly passing, " + newlyFailing + " newly failing)";
        }
    }

    public Delta compareWithTree(TestRunReport candidate) {
        Set<String> now = failingNames(candidate);
        if (treeNotCompiling) return new Delta("BETTER", now.size(), null, 0, 0);
        Set<String> tree = treeFailing;
        if (tree == null) return new Delta("UNKNOWN", now.size(), null, 0, 0);
        int newlyFailing = (int) now.stream().filter(t -> !tree.contains(t)).count();
        int newlyPassing = (int) tree.stream().filter(t -> !now.contains(t)).count();
        String verdict = now.size() > tree.size() ? "WORSE"
                : now.size() < tree.size() && newlyFailing == 0 ? "BETTER" : "SAME";
        return new Delta(verdict, now.size(), tree.size(), newlyFailing, newlyPassing);
    }

    /** A candidate's run, or null when this evaluation has none; kept until the candidate merges or the next. */
    public void candidateRan(TestRunReport report) {
        candidateFailing = report == null ? null : failingNames(report);
        candidateUncompiled = null;
    }

    /** A candidate's run whose tests did not compile: the test files that do not are kept for the merge. */
    public void candidateDidNotCompile() {
        candidateDidNotCompile(lastRunDidNotCompile ? lastUncompiled : null);
    }

    public void candidateDidNotCompile(Set<String> files) {
        candidateFailing = null;
        candidateUncompiled = files == null || files.isEmpty() ? null : Set.copyOf(files);
    }

    /**
     * The candidate merged: its failing tests are the tree's now, or, when its tests did not compile, the test
     * files that do not. A merge with no candidate run leaves it unknown.
     */
    public void candidateMerged() {
        setTreeFailing(candidateFailing);
        treeNotCompiling = candidateUncompiled != null;
        treeUncompiled = candidateUncompiled;
        candidateFailing = null;
        candidateUncompiled = null;
    }

    /**
     * T6-T: a candidate whose tests still do not compile, against a tree whose tests do not either -- by the test
     * files that do not compile. BETTER: every one that fails with it fails without it, and at least one compiles
     * now; WORSE: one compiles without it and not with it; SAME: the same files; UNKNOWN: either side unknown, or
     * the candidate's run has a compiler error outside the tests (its main code does not compile).
     *
     * <p>Ladder-grind, field44 (0 of 3, every run 1/51): the specification compiled only once four classes changed
     * together. Every run had candidates after which a whole specification class compiled (ProtectedPathsPromptTest,
     * seven candidates in three runs), all rejected because the rest still did not; nothing was merged after minute
     * 4, so no step was ever kept. The count of errors is no measure: a class that appears turns one "cannot find
     * class" into one error per missing member. A test file that compiles is.
     */
    public Delta compareUncompiledWithTree() {
        return compareUncompiledWithTree(lastRunDidNotCompile ? lastUncompiled : null);
    }

    public Delta compareUncompiledWithTree(Set<String> now) {
        Set<String> tree = treeUncompiled;
        if (!treeNotCompiling || tree == null || now == null || tree.isEmpty() || now.isEmpty()) {
            return new Delta("UNKNOWN", now == null ? 0 : now.size(), tree == null ? null : tree.size(), 0, 0, true);
        }
        int newly = (int) now.stream().filter(f -> !tree.contains(f)).count();
        int fixed = (int) tree.stream().filter(f -> !now.contains(f)).count();
        String verdict = newly > 0 ? "WORSE" : fixed > 0 ? "BETTER" : "SAME";
        return new Delta(verdict, now.size(), tree.size(), newly, fixed, true, List.copyOf(now));
    }

    /**
     * The test sources among a run's error files, relative to the project; null when a file outside the tests
     * has an error too (the run is not one of "the tests do not compile") or none is named.
     */
    static Set<String> uncompiledFiles(List<String> errorFiles, String projectRoot) {
        if (errorFiles == null || errorFiles.isEmpty()) return null;
        String root = projectRoot == null ? "" : projectRoot.replace('\\', '/');
        if (!root.isEmpty() && !root.endsWith("/")) root += "/";
        Set<String> out = new java.util.TreeSet<>();
        for (String f : errorFiles) {
            String rel = f.replace('\\', '/');
            if (!root.isEmpty() && rel.startsWith(root)) rel = rel.substring(root.length());
            if (!rel.startsWith("src/test/")) return null;
            out.add(rel);
        }
        return out;
    }

    /** The failing tests of the tree as merged, while known. */
    public Optional<Set<String>> treeFailing() {
        return Optional.ofNullable(treeFailing);
    }

    /** T6-T: the last run's blocker, empty when the last run passed or none has run. */
    public Optional<String> lastBlocker() {
        return Optional.ofNullable(lastBlocker);
    }

    private static String crop(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /**
     * True when the goal spec calls for automated tests. Generic by design — it matches the word
     * "test"/"tests", never a test-framework name (ecosystem data lives in tables, not framework
     * code). Conservative direction: if a spec mentions tests at all, requiring them errs toward an
     * honest "tests missing" non-completion rather than a vacuous pass.
     */

    /** True when at least one {@code .java} file lives under a {@code src/test} dir in the project. */
    private boolean testSourcesPresent(Path projectRoot) {
        if (!Files.isDirectory(projectRoot)) {
            return false;
        }
        try (Stream<Path> walk = Files.walk(projectRoot)) {
            return walk.anyMatch(p -> {
                String s = p.toString().replace('\\', '/');
                return s.endsWith(".java") && s.contains("/src/test/");
            });
        } catch (IOException e) {
            // Fail safe: a scan error must not block an otherwise-clean completion.
            log.debug("T4-AN-2: test-source scan failed ({}) — treating as present", e.getMessage());
            return true;
        }
    }
}
