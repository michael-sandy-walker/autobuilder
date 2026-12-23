package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.build.BrokenTestQuarantine;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.build.TestRequirement;
import com.walpro.autobuilder.run.goal.GoalView;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Root closure's judgment (T4-MD step 3, option A): each check returns what it decided, as a {@link ClosureVerdict},
 * and changes no goal. A check may still repair the project's files on its way (a missing test dependency, quarantined
 * unrequested tests) -- that changes the tree it judges, not the goals. Moved here one check at a time, in the order
 * closure runs them. The judgments the cycle applies -- an exhausted subgoal that is in fact done, an 'already
 * implemented' answer -- are public: {@code CycleCoordinator} applies them (T4-MC).
 */
public final class ClosureEvaluator {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ClosureEvaluator.class);

    /**
     * One closure attempt: the root, the specification it is judged against, the cycle it runs in, and the
     * specification-bound behavioural criteria the boot check executes (read only when that check runs).
     */
    record Attempt(String rootId, String specification, String cycleId, Supplier<List<String>> behaviouralCriteria,
                   Supplier<java.util.Map<String, String>> output,
                   Supplier<com.walpro.autobuilder.goal.purpose.PurposeService> requirements,
                   Supplier<java.nio.file.Path> outputRoot,
                   Supplier<List<IntentCheck.Missing>> unusedInputs,
                   java.util.function.Function<String, GoalView> exactTwin) {}

    /** The checks closure runs; a null one is not wired and abstains. */
    record Checks(com.walpro.autobuilder.structure.EndpointSurfaceQuery endpoints, PackageGate packageGate,
                  BootGate bootGate, TestRunGate testRunGate, BrokenTestQuarantine brokenTestQuarantine,
                  Criteria criteria) {

        Checks(com.walpro.autobuilder.structure.EndpointSurfaceQuery endpoints, PackageGate packageGate,
               BootGate bootGate, TestRunGate testRunGate, BrokenTestQuarantine brokenTestQuarantine) {
            this(endpoints, packageGate, bootGate, testRunGate, brokenTestQuarantine, Criteria.NONE);
        }
    }

    /** What the criteria check reads with: the verifiers, the probes and the objective's own tests. */
    record Criteria(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier,
                    com.walpro.autobuilder.build.ClosureClaimVerifier claimVerifier,
                    com.walpro.autobuilder.build.ExercisableCriterionQuery exercisable,
                    com.walpro.autobuilder.build.ValueObservationProbe valueObservation,
                    com.walpro.autobuilder.build.ProtectedPaths protectedPaths,
                    DerivedTests derivedTests, ObjectiveMetClosure objectiveMet) {
        static final Criteria NONE = new Criteria(null, null, null, null, null, null, null);
    }

    private final Criteria criteria;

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
        this.criteria = checks.criteria();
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
                .map(endpoint -> List.of(RequirementsView.MAPPING_EXISTS_PREFIX + endpoint
                        + RequirementsView.MAPPING_EXISTS_SUFFIX))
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
        var withheld = packageGate.withheld();
        if (withheld.isPresent()) return uncheckable(withheld.get());
        String cycleId = attempt.cycleId();
        var scope = new CapabilityRunner.Scope(cycleId, List.of(attempt.rootId()));
        var observed = packageGate.observePackageable(scope);
        Optional<String> failure = observed.blocker();
        // The packaging step compiles test sources (its -DskipTests skips only execution), so a missing test
        // dependency first fails HERE; the in-cycle consult never fires (2026-07-02 run 2: closure reached 0
        // required blockers, then churned to a T2-CB halt on `cannot find symbol: class Test`).
        if (failure.isPresent() && failure.get().contains("src/test/") && packageGate.repairTestDependency(cycleId)) {
            // The live package supplies the archive that the boot check after this one uses.
            observed = packageGate.observePackageable(scope);
            failure = observed.blocker();
            if (failure.isEmpty()) log.info("T4-BN-3: packaging failure cleared by adding the test dependency — closure proceeds");
        }
        // Runs 2/16/17 died in this trap with the removal offered only as prose the model never took (run 17: a
        // false give-up on a runtime-correct artifact). The quarantine owns the repair-round discipline; a
        // specification that asks for tests never reaches it.
        if (failure.isPresent() && brokenTestQuarantine != null && failure.get().contains("src/test/")
                && !failure.get().contains("src/main/") && !TestRequirement.statedIn(attempt.specification())) {
            List<String> quarantined = brokenTestQuarantine.recordBlockedVisit(attempt.rootId(), failure.get(), cycleId);
            if (!quarantined.isEmpty()) {
                observed = packageGate.observePackageable(scope);
                failure = observed.blocker();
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
        List<String> protectedFailing = protectedAmong(observed.errorFiles(), attempt);
        return failure.map(text -> new ClosureVerdict.Refusal("T4-AN-8", text, new ClosureVerdict.Repair(
                protectedFailing.isEmpty()
                        ? "[BUILD_FIX] Make the application packageable and startable — packaging failed: " + text
                        : BlockerTypes.BUILD_FIX_DESCRIPTION_PREFIX + " " + withoutChangingProtected(protectedFailing, text),
                true,
                List.of("The project packages into a startable application artifact without build errors"),
                BlockerTypes.GATE_PACKAGE, null), List.of()));
    }

    /**
     * The project may not be checked: someone withdrew the verifier in the project journal. That is no "could not be
     * measured", which refuses nothing -- the check was taken away, and only its return lets the root close. The run
     * pauses on the withdrawal itself ({@code StopPolicy}), read from the journal, so it goes on once it is lifted.
     */
    private static Optional<ClosureVerdict.Refusal> uncheckable(String withheld) {
        return Optional.of(new ClosureVerdict.Refusal("T4-ME", "the project cannot be checked before it closes: " + withheld,
                null, List.of()));
    }

    /**
     * T1-IE: what a build-fix item says when the build fails only in files that must not be changed -- where an
     * allowed fix lies, and what to answer when there is none. Before, the item named the failure in a protected test
     * and evolution was asked for it 20 times in a row (run 2026-11-23_03-29-34), answering each time that the file
     * was protected.
     */
    public static String withoutChangingProtected(List<String> protectedFailing, String failure) {
        return "Make the project build without changing a protected file — the build fails in "
                + String.join(", ", protectedFailing) + ", which must not be changed: " + failure
                + " Provide what those files need in files that are not protected (for a missing symbol: the class or"
                + " method they use). If no change outside the protected files can fix it, answer #NoDiff and say so.";
    }

    /** The failing files that lie in a protected path, relative to the output; empty when none or not wired. */
    private List<String> protectedAmong(List<String> errorFiles, Attempt attempt) {
        if (criteria.protectedPaths() == null || errorFiles.isEmpty()) return List.of();
        java.nio.file.Path root = attempt.outputRoot() == null ? null : attempt.outputRoot().get();
        List<String> relative = new java.util.ArrayList<>();
        for (String f : errorFiles) {
            String rel = f;
            if (root != null) {
                java.nio.file.Path p = java.nio.file.Path.of(f);
                if (p.isAbsolute() && p.normalize().startsWith(root.toAbsolutePath().normalize())) {
                    rel = root.toAbsolutePath().normalize().relativize(p.normalize()).toString().replace('\\', '/');
                }
            }
            relative.add(rel);
        }
        // Only when every failing file is protected: one allowed file among them is where the fix goes.
        return relative.stream().allMatch(criteria.protectedPaths()::isProtected) ? relative : List.of();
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
        var withheld = bootGate.withheld();
        if (withheld.isPresent()) return uncheckable(withheld.get());
        Optional<String> failure = bootGate.observeForClosure(new CapabilityRunner.Scope(attempt.cycleId(), List.of(attempt.rootId())),
                attempt.specification(), attempt.behaviouralCriteria().get(), true).refutation()
                .map(com.walpro.autobuilder.run.goal.ClaimRefutation::description);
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
        var withheld = testRunGate.withheld();
        if (withheld.isPresent()) return uncheckable(withheld.get());
        boolean testsRequired = TestRequirement.statedIn(attempt.specification());
        Optional<String> failure = testRunGate.runForClosure(
                new CapabilityRunner.Scope(attempt.cycleId(), List.of(attempt.rootId())), testsRequired);
        // Run 2 (2026-07-03) churned to a T2-CB halt on this work item: the model had authored a hollow test
        // unprompted and repair was the only resolution offered. When the goal never asked for tests, removing broken
        // self-authored tests is an honest resolution; absence still blocks whenever the specification requires tests.
        String resolutionHint = testsRequired ? ""
                : " (repair is preferred; since the goal specification does not call for"
                        + " automated tests, removing test sources that cannot be made to"
                        + " pass is also an acceptable resolution)";
        return failure.map(observed -> new ClosureVerdict.Refusal("T4-AN-2", observed, new ClosureVerdict.Repair(
                WorkItemIntake.TEST_SUITE_WORK_ITEM + observed + resolutionHint, true,
                List.of("The project's own automated test suite passes"), BlockerTypes.GATE_TEST, null), List.of()));
    }

    /**
     * Criteria (T4-BP-3, T4-DK, T4-DT, T4-CQ, T6-T): the passing criteria and the seed's obligations, verified against
     * the code that exists now. The checks before this one prove the artifact compiles and its tests pass; closure
     * otherwise trusts each subgoal's banked criteria, which score-based and no-change promotion can set without
     * verifying the final code -- so a hollow artifact reached a false COMPLETED (2026-06-16). Conservative: abstains on
     * no observation, refuses only on a confirmed-unconfirmed criterion. Empty when it has nothing to say, and the
     * root completes on the ledger.
     */
    Optional<ClosureVerdict> criteria(Attempt attempt, java.util.Set<String> passingCriteria) {
        if (criteria.verifier() == null) return Optional.empty();
        var requirements = attempt.requirements().get();
        // T4-CQ: the SEED's obligations are checked even when no banked criterion survives -- a run whose subgoal
        // criteria were all AUTHORED closed GOAL_FULFILLED with the seed never consulted (run 2026-09-24_12-09-57).
        if (passingCriteria.isEmpty() && uncoveredSeed(requirements, List.of()).isEmpty()) return Optional.empty();
        java.util.Map<String, String> output = attempt.output().get();
        // T4-DK (open half): the seed's own obligations go to the same verifier; a requirement whose subgoal was given
        // up or subsumed left the ledger unchecked (run 2026-08-28_05-27-49: a placeholder renderer, no HUD).
        // Requirements a banked criterion covers are not asked twice.
        List<String> toVerify = new java.util.ArrayList<>(passingCriteria);
        // T6-T: a banked criterion that restates a rule: line guides the work and never blocks it.
        List<String> rules = requirements.rules();
        // T4-EC slice 5: a claim held as a conflict, or set aside by a decision, is no requirement to verify.
        toVerify.removeIf(c -> requirements.linesOut().contains(c.strip()));
        List<String> restated = toVerify.stream()
                .filter(c -> com.walpro.autobuilder.run.goal.SeedRequirements.restatesRule(c, rules)).toList();
        if (!restated.isEmpty()) {
            toVerify.removeAll(restated);
            log.info("T6-T: {} banked criterion(s) restate a rule: line -- they guide the work, closure does not"
                    + " check them: {}", restated.size(), String.join("; ", restated));
        }
        List<String> uncoveredSeed = uncoveredSeed(requirements, toVerify);
        if (!uncoveredSeed.isEmpty()) {
            log.info("T4-DK: {} seed requirement(s) are covered by no banked criterion — "
                    + "verifying them against the artifact too", uncoveredSeed.size());
            toVerify.addAll(uncoveredSeed);
        }
        // T4-DT: the specification's own obligations go to the EXECUTION probe before a model reads the source for
        // them; where it speaks it outranks the reading, because it ran the tool (run 2026-09-10_21-46-44 closed at
        // 15/19 with a model calling a parse satisfied that running the artifact refutes).
        Optional<String> refutedByExecution = refuteByExecution(attempt, uncoveredSeed);
        if (refutedByExecution.isPresent()) {
            log.warn("T4-DT: root closure REFUSED by the running artifact — {}", refutedByExecution.get());
            // Its criteria are the EXERCISABLE subset: an obligation no probe can judge would keep the item open for
            // the run's life. Without one, the item carries none and no gate.
            List<String> doneWhen = criteria.exercisable() == null ? List.of()
                    : criteria.exercisable().exercisable(uncoveredSeed, attempt.specification());
            return Optional.of(new ClosureVerdict.Refusal("T4-DT", refutedByExecution.get(), new ClosureVerdict.Repair(
                    "[BUILD_FIX] The running artifact contradicts the specification — " + refutedByExecution.get(), true,
                    doneWhen, doneWhen.isEmpty() ? null : BlockerTypes.GATE_CRITERIA, null), List.of(),
                    ClosureVerdict.Recording.NOT_RECORDED));
        }
        // T4-CQ: an obligation naming an entry point is answered by the test sources before a model is asked (run
        // 2026-09-25_04-35-01 closed at 6/11 over a test that asserted only that a string came back). Only ever a
        // refusal; the SEED's obligations only.
        java.util.Map<String, com.walpro.autobuilder.build.EntryPointAssertions.Finding> unasserted =
                com.walpro.autobuilder.build.EntryPointAssertions.unmet(requirements.verifiableObligationsOrSplit(), output);
        if (!unasserted.isEmpty() && criteria.protectedPaths() != null && output.containsKey("pom.xml")
                && criteria.protectedPaths().coversMavenTestTrees(attempt.outputRoot().get())) {
            String reason = "closure requires a Java test that calls an entry point and asserts its return value,"
                    + " but the operator protects all Maven test sources: " + unasserted.values().stream()
                    .map(com.walpro.autobuilder.build.EntryPointAssertions.Finding::describe)
                    .distinct().limit(5).collect(java.util.stream.Collectors.joining("; "));
            return Optional.of(new ClosureVerdict.Refusal("T4-CQ", reason, null, new java.util.ArrayList<>(unasserted.keySet()),
                    ClosureVerdict.Recording.UNANSWERABLE));
        }
        // T4-CQ: where a test already calls the entry point, OBSERVE what it returns, so the work item carries the
        // value to assert instead of asking the model to guess it.
        String observedValues = "";
        if (!unasserted.isEmpty() && criteria.valueObservation() != null) {
            var observations = criteria.valueObservation().observe(unasserted, output,
                    attempt.cycleId().equals("completion-edge") ? "closure" : attempt.cycleId());
            if (!observations.isEmpty()) {
                observedValues = " Observed by running the existing tests: " + observations.stream()
                        .map(com.walpro.autobuilder.build.ValueObservationProbe.Observation::describe)
                        .reduce((a, b) -> a + "; " + b).orElse("") + ".";
            }
        }
        final String observedSuffix = observedValues;
        var verification = unasserted.isEmpty()
                ? criteria.verifier().verifyCompletion(new CapabilityRunner.Scope(attempt.cycleId(), List.of(attempt.rootId())),
                        attempt.specification(), toVerify, output)
                : com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.blocked(
                        unasserted.size() + " obligation(s) name an entry point no test calls and value-asserts: "
                                + unasserted.values().stream().map(
                                        com.walpro.autobuilder.build.EntryPointAssertions.Finding::describe)
                                        .distinct().limit(5).reduce((a, b) -> a + "; " + b).orElse("")
                                + ". To learn a value you do not know, assert your best guess with an equality"
                                + " assertion: the test run reports what the code actually returned ('but was'),"
                                + " and that is the value to assert." + observedSuffix,
                        new java.util.ArrayList<>(unasserted.keySet()));
        if (!unasserted.isEmpty()) {
            log.warn("T4-CQ: root closure refused by the test sources -- {}", verification.unconfirmed().orElse(""));
        }
        if (!verification.answered()) {
            log.warn("T4-BP-3: completion verification gave no verdict (no answer, or criteria it could not settle"
                    + " on whole files) — deferring completion; an unanswered check must not complete the root");
            return Optional.of(new ClosureVerdict.Deferral("the completion verification gave no verdict"));
        }
        Optional<String> unconfirmed = verification.unconfirmed();
        ObjectiveMetClosure objective = criteria.objectiveMet();
        if (unconfirmed.isEmpty() && !verification.outsideTree().isEmpty()) {
            // T6-T: everything this tree can answer is confirmed; what is left asks only for files the tree does not
            // have (run 2026-10-19_01-35-23 deferred every closure for an hour). Close only on the objective met by
            // the project's own tests, naming them open; without that, defer.
            if (objective == null || !objective.objectiveMet()) {
                log.warn("T6-T: {} criterion(s) cannot be judged in this tree and the objective is not met by the"
                        + " project's own tests -- deferring completion: {}", verification.outsideTree().size(),
                        String.join("; ", verification.outsideTree()));
                return Optional.of(new ClosureVerdict.Deferral("criteria outside this tree, the objective not met"));
            }
            return Optional.of(new ClosureVerdict.Completion(ObjectiveMetClosure.outsideTreeReason(verification.outsideTree())));
        }
        if (unconfirmed.isPresent() && objective != null && objective.objectiveMet()
                && objective.allStalled(verification.unconfirmedCriteria())) {
            return Optional.of(new ClosureVerdict.Completion(ObjectiveMetClosure.reason(verification.unconfirmedCriteria())));
        }
        if (unconfirmed.isEmpty()) return Optional.empty();
        // The work item's done-when is the unmet criteria themselves: left criteria-less, promotion declared the
        // log-text description the criterion and the next verification blocked on the blob (run 4, 2026-07-03). Not a
        // check's own observation: the criteria are the SPECIFICATION's requirements, stamped with the criteria gate
        // so the build-health readers tell them apart (run 2026-08-30_00-06-00 retired one on a COMPILE_OK).
        return Optional.of(new ClosureVerdict.Refusal("T4-BP-3", unconfirmed.get(), new ClosureVerdict.Repair(
                "[BUILD_FIX] Implement the unconfirmed acceptance criteria against the current code — " + unconfirmed.get(),
                false, verification.unconfirmedCriteria(), BlockerTypes.GATE_CRITERIA, null),
                verification.unconfirmedCriteria()));
    }

    /**
     * The seed obligations closure still has to ask about. A line marked {@code gate: tests} is the test check's --
     * which ran and passed, or closure would not be here -- unless that check is off; a line whose test was written
     * from its wording and accepted is in the suite, so the test check answers it too (T6-U).
     */
    private List<String> uncoveredSeed(com.walpro.autobuilder.goal.purpose.PurposeService requirements, List<String> banked) {
        List<String> uncovered = new java.util.ArrayList<>(requirements.notAlreadyCoveredVerifiable(banked));
        List<String> testGateLines = new java.util.ArrayList<>(
                requirements.answeredByGate(com.walpro.autobuilder.run.goal.SeedRequirements.GATE_TESTS));
        if (criteria.derivedTests() != null) {
            java.util.Set<String> accepted = criteria.derivedTests().acceptedRequirements();
            List<String> answered = requirements.answeredByGate(com.walpro.autobuilder.run.goal.SeedRequirements.GATE_DERIVED)
                    .stream().filter(accepted::contains).toList();
            uncovered.removeAll(answered);
            testGateLines.addAll(answered);
        }
        if (testGateLines.isEmpty()) return uncovered;
        if (testRunGate != null && testRunGate.isLive()) {
            log.info("T4-CQ: {} seed obligation(s) answered by the test gate, not by a reading: {}",
                    testGateLines.size(), testGateLines);
        } else {
            uncovered.addAll(testGateLines);
        }
        return uncovered;
    }

    /**
     * T4-DT: runs the specification's uncovered obligations against the artifact; a contradiction, if one is observed.
     * Abstains on everything the probe abstains on -- absence of evidence is no refutation here either.
     */
    private Optional<String> refuteByExecution(Attempt attempt, List<String> uncoveredSeed) {
        if (criteria.claimVerifier() == null || uncoveredSeed.isEmpty()) return Optional.empty();
        try {
            // T4-CU: only the prose -- an uncovered SEED obligation, no bank to narrow, no item to name.
            return criteria.claimVerifier().refute(attempt.rootId(), uncoveredSeed, attempt.specification())
                    .map(com.walpro.autobuilder.run.goal.ClaimRefutation::description);
        } catch (RuntimeException e) {
            log.warn("T4-DT: execution check of the seed's obligations failed ({}) — treating as "
                    + "unchecked, not as refuted", e.toString());
            return Optional.empty();
        }
    }

    /**
     * What the planner reads of a subgoal for the ledger: its banked criteria, whether a criterion was authored beyond
     * the specification, whether a failure of it is absorbed (optional in the journal and not needed by the planner),
     * and whether its criteria count toward the root (spec traceability, T4-BT).
     */
    record SubgoalReadings(java.util.function.Function<GoalView, java.util.Map<Integer, Boolean>> bank,
                           java.util.function.BiPredicate<GoalView, Integer> authored,
                           java.util.function.Predicate<GoalView> absorbed,
                           java.util.function.Predicate<GoalView> countsForTheRoot) {}

    /**
     * What the subgoals' closure checks say: the blockers, how many passed (and of those, how many were subsumed),
     * and the criteria the passing ones bring to the completion verification.
     */
    record Ledger(List<String> blockers, int passing, int subsumed, java.util.LinkedHashSet<String> passingCriteria) {}

    /** T6-U: the requirements' tests are still being written; closure waits for them. */
    Optional<ClosureVerdict.Deferral> testsBeingWritten() {
        if (criteria.derivedTests() == null || !criteria.derivedTests().pending()) return Optional.empty();
        log.info("T6-U: root closure deferred -- the requirements' tests are still being written");
        return Optional.of(new ClosureVerdict.Deferral("the requirements' tests are still being written"));
    }

    /**
     * T2-EI hierarchical closure: each subgoal's check, the blockers and the criteria the completion verification is
     * asked about. Under depth-first, a failed EXTRA subgoal (a nested augmentation, e.g. an unrequested test leaf) is
     * absorbed -- the 2026-06-24 run died on a lone given-up test leaf; required failures still block.
     */
    Ledger ledger(List<? extends GoalView> subgoals, SubgoalReadings readings) {
        List<String> blockers = new java.util.ArrayList<>();
        int passing = 0;
        int subsumed = 0;
        int absorbedExtra = 0;
        java.util.LinkedHashSet<String> passingCriteria = new java.util.LinkedHashSet<>();
        for (GoalView sg : subgoals) {
            SubgoalCheck check = check(sg, readings);
            if (check.passes()) {
                passing++;
                if (sg.getStatus() == com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED) subsumed++;
                // A build-fix goal's done-ness belongs to the deterministic checks (they re-prove build health at
                // every attempt); its criteria are build-status facts a reader of the source cannot judge -- except
                // the criteria gate's own item, whose criteria are the requirements this verification checks.
                if (BlockerTypes.isBuildFix(sg) && !BlockerTypes.isFromCriteriaGate(sg)) continue;
                // Only criteria of goals the specification traces count (run 11: a planner stepping stone's
                // state-snapshot criterion walled the verification); a specification without that signal keeps all.
                if (!readings.countsForTheRoot().test(sg)) continue;
                List<String> declared = sg.getAcceptanceCriteria();
                for (int ci = 0; ci < declared.size(); ci++) {
                    String c = declared.get(ci);
                    // Run 19: an AUTHORED criterion never joins the verification -- an invented requirement re-checked
                    // at the root is how a false refusal walls the whole run.
                    if (c != null && !readings.authored().test(sg, ci + 1)) passingCriteria.add(c);
                }
            } else if (readings.absorbed().test(sg)) {
                absorbedExtra++;
                log.info("T2-EI: absorbing EXTRA-origin closure failure for subgoal [{}] ({}) — not a root blocker",
                        sg.getId(), check.reason());
            } else {
                blockers.add(sg.getId() + ": " + check.reason());
            }
        }
        if (absorbedExtra > 0) {
            log.warn("T2-EI: {} EXTRA-origin subgoal failure(s) absorbed at closure (depth-first); {} required blocker(s) remain",
                    absorbedExtra, blockers.size());
        }
        return new Ledger(blockers, passing, subsumed, passingCriteria);
    }

    /**
     * Required subgoals block closure (T2-DR). A COMPLETED blocker whose banked criteria contradict its completion
     * claim is reopened once (run 18: a no-change promotion had raced ahead of its criteria check); failing that, a
     * given-up blocker whose tree the operator's suite has improved since is reopened once (T6-T, field52 run 1: a
     * give-up judged on a tree that no longer existed); otherwise the root is given up.
     *
     * @param suiteNow the operator's suite on the tree now, or null when that reopen is off or unmeasured
     */
    ClosureVerdict recovery(List<? extends GoalView> subgoals, Ledger ledger, SubgoalReadings readings,
                            Supplier<com.walpro.autobuilder.run.build.TreeTestMeasure> suiteNow) {
        List<ClosureVerdict.Reopening> contradicted = new java.util.ArrayList<>();
        for (GoalView sg : subgoals) {
            if (sg.getStatus() != com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED) continue;
            SubgoalCheck check = check(sg, readings);
            if (check.passes()) continue;
            if (sg.getMetadata().get(GoalWorkingState.CLOSURE_EDGE_REOPENS) instanceof Number n && n.intValue() >= 1) continue;
            contradicted.add(new ClosureVerdict.Reopening(sg.getId(), check.reason(),
                    "COMPLETED blocker [" + sg.getId() + "] contradicts its banked criteria (" + check.reason() + ")"));
        }
        if (!contradicted.isEmpty()) return new ClosureVerdict.Reopen(contradicted, false);
        var now = suiteNow.get();
        if (now != null) {
            List<ClosureVerdict.Reopening> moved = new java.util.ArrayList<>();
            for (GoalView sg : subgoals) {
                if (sg.getStatus() != com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP) continue;
                if (!(sg.getMetadata().get(GoalWorkingState.SUITE_AT_GIVE_UP_COMPILES) instanceof Boolean compiles)
                        || !(sg.getMetadata().get(GoalWorkingState.SUITE_AT_GIVE_UP_FAILING) instanceof Number failing)) continue;
                var atGiveUp = new com.walpro.autobuilder.run.build.TreeTestMeasure(compiles, failing.intValue());
                if (!atGiveUp.worseThan(now)) continue;
                if (sg.getMetadata().get(GoalWorkingState.SUITE_MOVED_REOPENS) instanceof Number n && n.intValue() >= 1) continue;
                if (check(sg, readings).passes()) continue;
                moved.add(new ClosureVerdict.Reopening(sg.getId(), "The published suite has improved",
                        "given-up blocker [" + sg.getId() + "] reopened -- " + atGiveUp.describe()
                                + " when it was given up, " + now.describe() + " now"));
            }
            if (!moved.isEmpty()) return new ClosureVerdict.Reopen(moved, true);
        }
        return new ClosureVerdict.GiveUp(ledger.blockers().size() + " subgoal(s) blocking closure", ledger.blockers());
    }

    /** An evaluator that judges only with the criteria verifier: the judgments the cycle applies need no gate. */
    public static ClosureEvaluator verifyingWith(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier) {
        return new ClosureEvaluator(new Checks(null, null, null, null, null,
                new Criteria(verifier, null, null, null, null, null, null)));
    }

    /**
     * T1-CF: whether a goal's criteria are met as banked -- every declared criterion banked as passing. A goal that
     * declares none counts as met once it has merged with no give-up postponed. False for no goal.
     */
    public static boolean criteriaMet(GoalView goal, java.util.Map<Integer, Boolean> bank) {
        if (goal == null) return false;
        List<String> declared = goal.getAcceptanceCriteria();
        if (!declared.isEmpty()) {
            for (int i = 1; i <= declared.size(); i++) {
                if (!Boolean.TRUE.equals(bank.get(i))) return false;
            }
            return true;
        }
        return intOf(goal, GoalWorkingState.MERGES) > 0 && intOf(goal, GoalWorkingState.POSTPONED_GIVE_UPS) == 0;
    }

    private static int intOf(GoalView goal, String key) {
        return goal.getMetadata().get(key) instanceof Number n ? n.intValue() : 0;
    }

    /** What is known of an exhausted subgoal before it is given up. */
    public sealed interface Exhausted {
        /** Its criteria are met as banked: done, nothing to verify. */
        record Met() implements Exhausted {}
        /** Verified against the output now: every criterion answered passes; the answers are to be banked. */
        record Verified(java.util.Map<Integer, Boolean> answers) implements Exhausted {}
        /** Not shown done; what the verification answered (empty when it abstained), for the bank and the residue. */
        record Unshown(java.util.Map<Integer, Boolean> answers) implements Exhausted {}
    }

    /**
     * T1-CF, T4-BP step 3: whether a subgoal the cycle found exhausted is in fact done. Banked criteria are read first;
     * then one verification against the actual output, because work often lands under a sibling (2026-06-11: an
     * endpoint given up with unmet criteria while it sat implemented on disk).
     */
    public Exhausted exhausted(GoalView sg, java.util.Map<Integer, Boolean> bank,
                               com.walpro.autobuilder.run.CycleContextData context) {
        if (criteriaMet(sg, bank)) return new Exhausted.Met();
        if (criteria.verifier() == null) return new Exhausted.Unshown(java.util.Map.of());
        java.util.Map<Integer, Boolean> answers = criteria.verifier().verifyAndRecord(context, context.currentSubGoalId());
        return !answers.isEmpty() && answers.values().stream().allMatch(Boolean::booleanValue)
                ? new Exhausted.Verified(answers) : new Exhausted.Unshown(answers);
    }

    /**
     * T4-FL: the refusal of an 'already implemented' answer that criteria verification could not check, on an adopted
     * tree nothing has changed since adoption. On a tree the loop wrote, "the code is there" is a fair reading; on an
     * untouched adopted tree the code was there before the work was asked for (T4-FG attempt 2026-11-23_20-21-54).
     */
    public static final String VERIFICATION_ABSTAINED = "verification-abstained";

    /** The no-change verdict: the refusal, if any, and what the verification answered (to be banked when not empty). */
    public record NoDiff(Optional<String> refusal, java.util.Map<Integer, Boolean> answers) {}

    /**
     * T2-CC, T1-DN, T4-BP step 3, T4-FL: whether the evolution's 'already implemented' answer may complete the current
     * subgoal. Refused when the build failed or a banked criterion is unmet; otherwise verified against the output
     * before deciding (run 18: a verification recorded only after the promotion left a completed goal with unmet
     * criteria nothing retried), and an unmet answer refuses. An abstaining verification keeps the promotion --
     * the closure edge re-verifies -- unless the tree is adopted and unchanged.
     */
    public NoDiff noDiff(com.walpro.autobuilder.run.CycleContextData context, java.util.function.BooleanSupplier adoptedAndUnchanged) {
        var build = context.buildOutcome();
        if (build != null && build.failed()) return new NoDiff(Optional.of("build-failed"), java.util.Map.of());
        var banked = context.cumulativeCriteriaStatus();
        if (banked != null && banked.containsValue(Boolean.FALSE)) {
            return new NoDiff(Optional.of("criteria-unmet"), java.util.Map.of());
        }
        java.util.Map<Integer, Boolean> answers = java.util.Map.of();
        try {
            if (criteria.verifier() != null) answers = criteria.verifier().verifyForPromotion(context, context.currentSubGoalId());
        } catch (Exception e) {
            log.warn("T4-BP-1: #NoDiff criteria verification failed (no answer — promotion proceeds): {}", e.getMessage());
        }
        if (answers.containsValue(Boolean.FALSE)) return new NoDiff(Optional.of("verified-criteria-unmet"), answers);
        if (answers.isEmpty() && adoptedAndUnchanged.getAsBoolean()) {
            return new NoDiff(Optional.of(VERIFICATION_ABSTAINED), answers);
        }
        return new NoDiff(Optional.empty(), answers);
    }

    /**
     * T2-ES: whether a refusal is the disagreement between "already implemented" and the criteria -- an unmet one,
     * or none shown met ({@value #VERIFICATION_ABSTAINED}). A failed build is a different problem with its own actuator.
     */
    public static boolean isCriteriaDisagreement(String refusal) {
        return refusal != null && (refusal.endsWith("criteria-unmet") || refusal.equals(VERIFICATION_ABSTAINED));
    }

    /**
     * T4-MD D2: whether a subgoal's failure blocks the root -- from the specification, not from where the subgoal was
     * created. Required: a build or gate work item; a subgoal the specification's traceability binds (T4-BT, it names
     * a declared endpoint); otherwise one with a criterion the specification states (a missing stamp counts as stated:
     * the safe direction). Optional: test work the specification never asks for (T4-BT), or a subgoal whose every
     * criterion the loop authored. A goal with no criteria is required: its description is the requirement.
     *
     * <p>Decided where the criteria are set, before any outcome; the caller never lets it relax after work began.
     */
    static com.walpro.autobuilder.run.goal.SubgoalOrigin requiredness(GoalView goal, SpecTraceability.Binding traceability) {
        var required = com.walpro.autobuilder.run.goal.SubgoalOrigin.REQUIRED;
        if (BlockerTypes.isBuildFix(goal) || BlockerTypes.isFromGate(goal)) return required;
        if (traceability == SpecTraceability.Binding.REQUIRED) return required;
        if (traceability == SpecTraceability.Binding.EXTRA) return com.walpro.autobuilder.run.goal.SubgoalOrigin.EXTRA;
        List<String> declared = goal.getAcceptanceCriteria();
        if (declared.isEmpty()) return required;
        for (int i = 1; i <= declared.size(); i++) if (!CriteriaBinding.isAuthored(goal, i)) return required;
        return com.walpro.autobuilder.run.goal.SubgoalOrigin.EXTRA;
    }

    /** How an active subgoal was shown done: its criteria were already banked, or they pass against the code now. */
    enum DoneBy { BANKED, VERIFIED_NOW }

    /**
     * Whether an ACTIVE subgoal is done, asked before the loop lets go of it -- at a pause on a convergence stall
     * (T2-EH) and when replanning would prune it: every declared criterion banked as passing, or a verification
     * against the code now that passes every one. Empty when neither shows it; a verification that abstains or
     * answers only some criteria shows nothing. The verification records what it saw -- evidence, not a goal change.
     */
    Optional<DoneBy> doneByEvidence(GoalView sg, SubgoalReadings readings,
                                    com.walpro.autobuilder.run.CycleContextData context) {
        List<String> declared = sg.getAcceptanceCriteria();
        if (CriteriaLedger.allBanked(declared.size(), readings.bank().apply(sg))) return Optional.of(DoneBy.BANKED);
        List<String> criteriaNow = declared.stream().filter(java.util.Objects::nonNull).toList();
        if (criteria.verifier() == null || context == null || criteriaNow.isEmpty()) return Optional.empty();
        java.util.Map<Integer, Boolean> passMap = criteria.verifier().verifyAndRecord(
                context, sg.getId(), criteriaNow, sg.getDescription());
        return passMap.size() == criteriaNow.size() && passMap.values().stream().allMatch(Boolean::booleanValue)
                ? Optional.of(DoneBy.VERIFIED_NOW) : Optional.empty();
    }

    /** T2-DR: whether one subgoal lets the root close; the reason either way, for the log. */
    record SubgoalCheck(boolean passes, String reason) {}

    SubgoalCheck check(GoalView sg, SubgoalReadings readings) {
        var status = sg.getStatus();
        if (status == com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED) return new SubgoalCheck(true, "subsumed");
        if (status == com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE) return new SubgoalCheck(false, "still ACTIVE");
        // T4-MN: a given-up subgoal is FAILED in the journal, and the kernel fulfils no root over a failed required
        // subgoal; only an optional one is let go, by the ledger's absorption.
        if (status == com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP) return new SubgoalCheck(false, "given up");
        List<String> declared = sg.getAcceptanceCriteria();
        if (declared.isEmpty()) {
            // A COMPLETED goal with no declared criteria was accepted by the evaluation that promoted it: its
            // description was the requirement (2026-06-11: 2 of 4 final blockers were blocked on bookkeeping).
            return new SubgoalCheck(true, "completed; description was the requirement");
        }
        java.util.Map<Integer, Boolean> banked = readings.bank().apply(sg);
        List<Integer> unmet = new java.util.ArrayList<>();
        int authoredUnmet = 0;
        for (int i = 1; i <= declared.size(); i++) {
            Boolean passing = banked.get(i);
            if (passing == null || !passing) {
                // Run 19: an unmet AUTHORED criterion does not reopen a completed goal.
                if (readings.authored().test(sg, i)) authoredUnmet++;
                else unmet.add(i);
            }
        }
        if (unmet.isEmpty()) {
            return authoredUnmet > 0
                    ? new SubgoalCheck(true, "spec-bound criteria banked (" + authoredUnmet
                            + " unmet AUTHORED criterion(s) advisory, not blocking)")
                    : new SubgoalCheck(true, "all criteria banked");
        }
        return new SubgoalCheck(false, status + " with unmet criteria " + unmet);
    }

    /** T1-GG: the work a refusal for requirements no kept test answers raises, before the run halts on it. */
    static final String DERIVED_WORK_ITEM = "[BUILD_FIX] Make the code do what these requirements say -- no test written"
            + " from their wording passes on it yet: ";

    /**
     * T4-EC, T1-GV: what an input's intent says to use, and the project's own code does not. Asked at the point of
     * completion. The refusal says what is missing; the work item's criteria say what would answer it.
     */
    Optional<ClosureVerdict.Refusal> intentCheck(Attempt attempt) {
        List<IntentCheck.Missing> missing = attempt.unusedInputs().get();
        if (missing.isEmpty()) return Optional.empty();
        List<String> unused = missing.stream().map(IntentCheck.Missing::criterion).toList();
        String reason = "the project's own code does not use what an input's intent says to use: "
                + String.join("; ", missing.stream().map(IntentCheck.Missing::missing).toList());
        log.warn("T4-EC: root closure REFUSED -- {}", reason);
        return Optional.of(new ClosureVerdict.Refusal("T4-EC", reason, new ClosureVerdict.Repair(
                "[BUILD_FIX] Use what the input brought, in place of the project's own version of it -- "
                        + String.join("; ", unused), true, unused, BlockerTypes.GATE_CRITERIA, null, true),
                unused, ClosureVerdict.Recording.UNANSWERABLE_UNLESS_RAISED));
    }

    /**
     * T6-U: the lines marked {@code gate: derived-test} that no kept test answers, while the test check is live --
     * checked at the point of completion, not first: field112's runs were refused 31 to 77 times each while the loop
     * worked on, a refusal nothing in the run can lift. A dropped test that passes on the project's code is kept
     * first (T1-GG); the refusal is then work, until that work has had its go and the same requirements are open.
     */
    Optional<ClosureVerdict.Refusal> derivedRequirements(Attempt attempt) {
        var requirements = attempt.requirements();
        Optional<List<String>> open = derivedRequirementsNoTestAnswers(requirements);
        if (open.isPresent()) {
            criteria.derivedTests().acceptOnProjectCode();
            open = derivedRequirementsNoTestAnswers(requirements);
        }
        if (open.isEmpty()) return Optional.empty();
        String reason = "no test written from the requirement's wording could be kept for " + open.get().size()
                + " requirement(s), and a reading of the code does not confirm one: " + String.join("; ", open.get());
        log.warn("T6-U: root closure REFUSED -- {}", reason);
        String item = DERIVED_WORK_ITEM + String.join("; ", open.get());
        GoalView twin = attempt.exactTwin().apply(item);
        if (twin != null && twin.getStatus() != com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE) {
            return Optional.of(new ClosureVerdict.Refusal("T6-U", reason, null, open.get(),
                    ClosureVerdict.Recording.UNANSWERABLE));
        }
        return Optional.of(new ClosureVerdict.Refusal("T6-U", reason,
                new ClosureVerdict.Repair(item, false, List.of(), null, null), open.get(),
                ClosureVerdict.Recording.UNANSWERABLE_UNLESS_RAISED));
    }

    /**
     * The lines the operator marked {@code gate: derived-test} that no kept test answers, when the test check is live.
     * Never put to a reading: field111 closed at 14/16 twice on a model confirming a form the code lacked.
     */
    Optional<List<String>> derivedRequirementsNoTestAnswers(
            Supplier<com.walpro.autobuilder.goal.purpose.PurposeService> requirements) {
        if (criteria.derivedTests() == null || testRunGate == null || !testRunGate.isLive()) return Optional.empty();
        List<String> marked = requirements.get().answeredByGate(com.walpro.autobuilder.run.goal.SeedRequirements.GATE_DERIVED);
        if (marked.isEmpty()) return Optional.empty();
        java.util.Set<String> accepted = criteria.derivedTests().acceptedRequirements();
        List<String> open = marked.stream().filter(line -> !accepted.contains(line)).toList();
        return open.isEmpty() ? Optional.empty() : Optional.of(open);
    }
}
