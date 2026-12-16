package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.build.BrokenTestQuarantine;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.build.TestRequirement;

import java.util.List;
import java.util.Optional;

/**
 * Root closure's judgment (T4-MD step 3, option A): each check returns what it decided, as a {@link ClosureVerdict},
 * and changes no goal. A check may still repair the project's files on its way (a missing test dependency, quarantined
 * unrequested tests) -- that changes the tree it judges, not the goals. Moved here one check at a time, in the order
 * closure runs them; the rest are still {@code RootClosure}'s.
 */
final class ClosureEvaluator {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalPlannerService.class);

    /** One closure attempt: the root, the specification it is judged against, and the cycle it runs in. */
    record Attempt(String rootId, String specification, String cycleId) {}

    private final PackageGate packageGate;
    private final TestRunGate testRunGate;
    private final BrokenTestQuarantine brokenTestQuarantine;

    ClosureEvaluator(PackageGate packageGate, TestRunGate testRunGate, BrokenTestQuarantine brokenTestQuarantine) {
        this.packageGate = packageGate;
        this.testRunGate = testRunGate;
        this.brokenTestQuarantine = brokenTestQuarantine;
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
                BlockerTypes.GATE_PACKAGE), List.of()));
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
                List.of("The project's own automated test suite passes"), BlockerTypes.GATE_TEST), List.of()));
    }
}
