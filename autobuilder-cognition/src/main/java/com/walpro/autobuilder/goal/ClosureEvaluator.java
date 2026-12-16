package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.build.BrokenTestQuarantine;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.build.TestRequirement;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Root closure's judgment (T4-MD step 3, option A): each check returns what it decided, as a {@link ClosureVerdict},
 * and changes no goal. A check may still repair the project's files on its way (a missing test dependency, quarantined
 * unrequested tests) -- that changes the tree it judges, not the goals. Moved here one check at a time, in the order
 * closure runs them; the rest are still {@code RootClosure}'s.
 */
final class ClosureEvaluator {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalPlannerService.class);

    /**
     * One closure attempt: the root, the specification it is judged against, the cycle it runs in, and the
     * specification-bound behavioural criteria the boot check executes (read only when that check runs).
     */
    record Attempt(String rootId, String specification, String cycleId, Supplier<List<String>> behaviouralCriteria,
                   Supplier<java.util.Map<String, String>> output) {}

    /** The checks closure runs; a null one is not wired and abstains. */
    record Checks(com.walpro.autobuilder.structure.EndpointSurfaceQuery endpoints, PackageGate packageGate,
                  BootGate bootGate, TestRunGate testRunGate, BrokenTestQuarantine brokenTestQuarantine) {}

    private final com.walpro.autobuilder.structure.EndpointSurfaceQuery endpoints;

    private final PackageGate packageGate;
    private final BootGate bootGate;
    private final TestRunGate testRunGate;
    private final BrokenTestQuarantine brokenTestQuarantine;

    ClosureEvaluator(Checks checks) {
        this.endpoints = checks.endpoints();
        this.packageGate = checks.packageGate();
        this.bootGate = checks.bootGate();
        this.testRunGate = checks.testRunGate();
        this.brokenTestQuarantine = checks.brokenTestQuarantine();
    }

    /**
     * Coverage (T2-EI D2, T4-CV): every endpoint the specification names has a request mapping in the output, and an
     * application source declares an entry point -- the deterministic half of the coverage invariant, ahead of every
     * model-asking check. False completion #2 lacked it: the ledger was clean because resources 2-3 were never
     * planned. An artifact that cannot start serves nothing the specification names, so the missing entry point is
     * raised in the same pass, first (six recorded runs ended `Unable to find main class` with a compiling,
     * endpoint-bearing tree). Abstains when the output cannot be seen or the specification names no endpoints.
     */
    Optional<ClosureVerdict.CoverageGaps> coverage(Attempt attempt) {
        if (endpoints == null) return Optional.empty();
        java.util.Map<String, String> output = attempt.output().get();
        List<String> gaps = new java.util.ArrayList<>();
        boolean entryPointMissing = output != null && !output.isEmpty()
                && endpoints.specRequiresRunnableArtifact(attempt.specification())
                && !com.walpro.autobuilder.build.EntryPointScan.hasJavaEntryPointInSources(output);
        if (entryPointMissing) gaps.add(com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM);
        gaps.addAll(endpoints.missingEndpointWorkItems(attempt.specification(), output));
        if (gaps.isEmpty()) return Optional.empty();
        return Optional.of(new ClosureVerdict.CoverageGaps(gaps, entryPointMissing, this::coverageItemCriteria));
    }

    /**
     * A coverage item's done-when is the mapping's existence (or the entry point), declared as a criterion so
     * promotion never falls back to the description -- a defect statement ("no request mapping ... exists")
     * unconfirmable once the endpoint is built (run 11 carried it into the completion set). Nothing else: the
     * specification's stated statuses reach the criterion probes through the behavioural criteria instead; attached
     * here they made a structural item a behavioural contract that could not close (run 2026-07-28_01-50-15: twelve
     * criteria on one coverage item whose mapping existed, four such items open, closure attempted once in 76
     * minutes; T2-EV corrected).
     */
    private List<String> coverageItemCriteria(String wording) {
        if (com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM.equals(wording)) {
            return List.of(com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION);
        }
        return endpoints.endpointFromWorkItem(wording)
                .map(endpoint -> List.of(GoalPlannerService.MAPPING_EXISTS_PREFIX + endpoint
                        + GoalPlannerService.MAPPING_EXISTS_SUFFIX))
                .orElse(List.of());
    }

    /**
     * Packaging (T4-AN-8): the project packages into a startable application. The compile-only probes never check
     * that; one package-level build at the completion edge does. A failure in test sources first gets the
     * deterministic repairs: the missing test dependency (T4-BN-3), and, on a goal whose specification never asked
     * for tests, quarantining test sources that do not compile (T4-BN-3 slice 2).
     */
    Optional<ClosureVerdict.Refusal> packaging(Attempt attempt) {
        if (packageGate == null) return Optional.empty();
        String cycleId = attempt.cycleId();
        Optional<String> failure = packageGate.verifyPackageable(cycleId);
        // The packaging step compiles test sources (its -DskipTests skips only execution), so a missing test
        // dependency first fails HERE; the in-cycle consult never fires (2026-07-02 run 2: closure reached 0
        // required blockers, then churned to a T2-CB halt on `cannot find symbol: class Test`).
        if (failure.isPresent() && failure.get().contains("src/test/") && packageGate.repairTestDependency(cycleId)) {
            // The live package supplies the archive that the boot check after this one uses.
            failure = packageGate.verifyPackageable(cycleId);
            if (failure.isEmpty()) log.info("T4-BN-3: packaging failure cleared by adding the test dependency — closure proceeds");
        }
        // Runs 2/16/17 died in this trap with the removal offered only as prose the model never took (run 17: a
        // false give-up on a runtime-correct artifact). The quarantine owns the repair-round discipline; a
        // specification that asks for tests never reaches it.
        if (failure.isPresent() && brokenTestQuarantine != null && failure.get().contains("src/test/")
                && !failure.get().contains("src/main/") && !TestRequirement.statedIn(attempt.specification())) {
            List<String> quarantined = brokenTestQuarantine.recordBlockedVisit(attempt.rootId(), failure.get(), cycleId);
            if (!quarantined.isEmpty()) {
                failure = packageGate.verifyPackageable(cycleId);
                if (failure.isEmpty()) {
                    log.info("T4-BN-3: packaging failure cleared by quarantining {} unrequested "
                            + "non-compiling test source(s) — closure proceeds", quarantined.size());
                }
            }
        } else if (failure.isEmpty() && brokenTestQuarantine != null) {
            brokenTestQuarantine.reset(attempt.rootId());
        }
        // The done-when is the requirement, not the captured build output; the package check re-decides it at every
        // closure attempt (T4-CC).
        return failure.map(observed -> new ClosureVerdict.Refusal("T4-AN-8", observed, new ClosureVerdict.Repair(
                "[BUILD_FIX] Make the application packageable and startable — packaging failed: " + observed, true,
                List.of("The project packages into a startable application artifact without build errors"),
                BlockerTypes.GATE_PACKAGE, null), List.of()));
    }

    /**
     * Boot (T4-BV, T4-CU, T4-DO): the freshly packaged artifact starts, serves, and passes the specification's
     * executable criteria. Packaging and compiling prove nothing about runtime: the 2026-07-02/03 fulfilled artifacts
     * passed every static check while their endpoints were unreachable, and false completion #2's jar died at launch.
     * Runs right after packaging, so the artifact observed is the one just packaged. This is the completion edge, the
     * one call site not inside a cycle, so the model fallback is permitted here (T4-DB, T4-CY).
     */
    Optional<ClosureVerdict.Refusal> boot(Attempt attempt) {
        if (bootGate == null) return Optional.empty();
        Optional<String> failure = bootGate.verifyBootsAndServes(attempt.cycleId(), attempt.specification(),
                attempt.behaviouralCriteria().get(), true);
        if (failure.isEmpty()) return Optional.empty();
        // T4-DO: before asking the model to make the artifact runnable, the deterministic answer -- a jar with no
        // Main-Class whose sources name one (the 2026-08-28 regression series). Here it is only the closure-edge
        // backstop: a run whose artifact cannot run stalls before closure, so the per-cycle route is the boot
        // check's own T1-GD branch (corrected 2026-09-21, run 2026-09-21_00-32-59).
        if (declareEntryPoint(attempt)) {
            log.warn("T4-DO: root closure blocked — the packaged artifact could not run; "
                    + "declared its entry point deterministically. Next cycle rebuilds.");
            return Optional.of(new ClosureVerdict.Refusal("T4-DO", "the packaged artifact could not run", null, List.of()));
        }
        // T4-DD item 3: the wording does not re-assert a completion model the artifact may not have -- the check's
        // own summary says what running it revealed. T4-DW: the claim is that the artifact does not run as the
        // specification states, so only a launch that served cleanly retires the item.
        return Optional.of(new ClosureVerdict.Refusal("T4-BV", failure.get(), new ClosureVerdict.Repair(
                "[BUILD_FIX] Make the packaged application behave as the specification states when run — "
                        + failure.get(), true, List.of(), BlockerTypes.GATE_BOOT, BlockerTypes.CLAIM_SERVES), List.of()));
    }

    /**
     * T4-DO, reached when the boot check did not refuse -- it abstained, is not wired, or found no fresh artifact --
     * so whether the artifact can run is asked once more before the root may close. A repair stops the attempt; the
     * next cycle's packaging rebuilds against the repaired build file. Not the early route it was once written as:
     * reaching this IS a closure attempt.
     */
    Optional<ClosureVerdict.Deferral> runnablePackaging(Attempt attempt) {
        if (!declareEntryPoint(attempt)) return Optional.empty();
        log.warn("T4-DO: the packaged artifact could not run; declared its entry point "
                + "deterministically at the packaging edge. Next cycle rebuilds.");
        return Optional.of(new ClosureVerdict.Deferral("the packaged artifact's entry point was declared"));
    }

    /**
     * Startup wiring (T4-CX, T4-BW): the static injection-wiring forecast finds no unresolved dependency. Asked only
     * after the boot check did not refuse -- including where it abstained -- so an unstartable artifact cannot
     * complete the root unobserved; as the last step of packaging it had blocked every boot (run 2026-07-27_22-48-26).
     */
    Optional<ClosureVerdict.Refusal> startupWiring(Attempt attempt) {
        if (packageGate == null) return Optional.empty();
        return packageGate.predictedStartupWiringFailure().map(observed -> new ClosureVerdict.Refusal("T4-BW", observed,
                new ClosureVerdict.Repair("[BUILD_FIX] Make the application startable — " + observed, true, List.of(),
                        BlockerTypes.GATE_PACKAGE, null), List.of()));
    }

    /** T4-MH: the package check's staged repair -- built and checked in a copy, then published. */
    private boolean declareEntryPoint(Attempt attempt) {
        return packageGate != null && packageGate.declareEntryPointIfArchiveCannotRun(attempt.cycleId());
    }

    /**
     * Tests (T4-AN-2): the project's own tests run and pass -- the first verified-packageable fulfilled artifact
     * (2026-06-12 18:00) had 7+ failing tests -- and exist when the specification asks for them (T4-AN-2b: otherwise
     * `mvn test` passes vacuously, observed 2026-06-22). The run is also the baseline candidates are compared with
     * (T6-T).
     */
    Optional<ClosureVerdict.Refusal> tests(Attempt attempt) {
        if (testRunGate == null) return Optional.empty();
        boolean testsRequired = TestRequirement.statedIn(attempt.specification());
        Optional<String> failure = testRunGate.runOnTree(attempt.cycleId(), testsRequired);
        // Run 2 (2026-07-03) churned to a T2-CB halt on this work item: the model had authored a hollow test
        // unprompted and repair was the only resolution offered. When the goal never asked for tests, removing broken
        // self-authored tests is an honest resolution; absence still blocks whenever the specification requires tests.
        String resolutionHint = testsRequired ? ""
                : " (repair is preferred; since the goal specification does not call for"
                        + " automated tests, removing test sources that cannot be made to"
                        + " pass is also an acceptable resolution)";
        return failure.map(observed -> new ClosureVerdict.Refusal("T4-AN-2", observed, new ClosureVerdict.Repair(
                GoalPlannerService.TEST_SUITE_WORK_ITEM + observed + resolutionHint, true,
                List.of("The project's own automated test suite passes"), BlockerTypes.GATE_TEST, null), List.of()));
    }
}
