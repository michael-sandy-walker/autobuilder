package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.BasicSignals;
import java.util.*;
import java.util.stream.Collectors;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.run.goal.SeedRequirements;
/**
 * Root closure: whether the root goal can complete now. The subgoals' closure checks form a ledger; required blockers
 * are recovered (reopened, or the root is given up); otherwise the gates run in order (coverage, packaging, boot, the
 * runnable-packaging repair, startup wiring, tests, criteria) and the first one that refuses ends the attempt. Every
 * goal it reads or writes goes through the planner.
 */
final class RootClosure {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalPlannerService.class);

    private final GoalPlannerService planner;

    RootClosure(GoalPlannerService planner) {
        this.planner = planner;
    }

    /**
     * T4-DK: a closure gate detected a real failure and could not inject its repair, because the
     * work item deduplicates against one already GIVEN_UP. **Exhausting the repair budget means
     * the requirement is unmet and currently unfixable — not that it is met.**
     *
     * <p>Seven gates (endpoints, coverage, packaging, boot, startup wiring, tests, criteria
     * re-verification) each drew the opposite conclusion and logged "proceeding with completion".
     * One invariant living in seven places is a missing capability, not seven policies
     * ([[feedback-one-invariant-one-home]]), and it produced the fourth false completion: on run
     * 2026-08-28_05-27-49 the criteria re-verification DID find unconfirmed criteria at the final
     * closure attempt, tried to block, hit this bypass, and the root completed on an artifact whose
     * renderer was a placeholder comment and whose HUD did not exist.
     *
     * <p>Refusing closure here cannot deadlock into a false success: the root simply does not
     * complete this cycle, and the existing exhaustion / convergence-stall machinery owns the
     * terminal. A stall is an honest halt; a fulfilled claim over an unmet requirement is not.
     *
     * <p><b>Measured safe before it was written:</b> across all seven archived {@code
     * GOAL_FULFILLED} runs, six used this bypass ZERO times — including both 23/23 runs and the
     * 12/12 CLI run. Only the false completion used it, twice. Tightening it costs no archived
     * success.
     */
    /**
     * T4-DT: run the specification's uncovered obligations against the artifact, and report a
     * contradiction if one is observed.
     *
     * <p>Abstains — empty — on everything the probe abstains on: no verifier wired, nothing stated,
     * an unpackageable tree, no obligation a probe can be built for. Absence of evidence is not a
     * refutation here any more than it is anywhere else in this chain.
     */
    private Optional<String> refuteUncoveredSeedByExecution(GoalEntity root, List<String> uncoveredSeed) {
        if (planner.closureClaimVerifier == null || uncoveredSeed == null || uncoveredSeed.isEmpty()) {
            return Optional.empty();
        }
        try {
            // T4-CU: this caller wants only the prose — it reports an uncovered SEED obligation,
            // not one of a work item's own criteria, so there is no bank to narrow and no repair
            // item to name. Mapping to the description keeps it exactly as it was.
            return planner.closureClaimVerifier.refute(root.getId(), uncoveredSeed, planner.specification())
                    .map(ClaimRefutation::description);
        } catch (RuntimeException e) {
            log.warn("T4-DT: execution check of the seed's obligations failed ({}) — treating as "
                    + "unchecked, not as refuted", e.toString());
            return Optional.empty();
        }
    }

    /**
     * The work item for a closure the artifact refuted, with a done-when the probe can re-check.
     *
     * <p><b>Its criteria are the EXERCISABLE subset, not everything offered.</b> An obligation no
     * probe can judge would sit on the item unverifiable and keep it open for the run's life, which
     * is walling — the failure this whole chain is built to avoid. The satisfied exercisable ones
     * cost nothing: they verify met and the item closes when the refuted one is repaired.
     */
    private void injectExecutionRefutation(GoalEntity root, String refutation, List<String> uncoveredSeed) {
        List<String> doneWhen = planner.exercisableCriterionQuery == null ? List.of()
                : planner.exercisableCriterionQuery.exercisable(uncoveredSeed, planner.specification());
        CoverageReviewResult injected = planner.workItems().injectCoverageGaps(root, List.of(
                "[BUILD_FIX] The running artifact contradicts the specification — " + refutation), true);
        if (injected.injected().isEmpty() || doneWhen.isEmpty()) return;
        for (String id : injected.injectedIds()) {
            // ⚠ MARKER FIRST, CRITERIA SECOND, for the reason recorded at the sibling site: the
            // binding stamp consults isFromCriteriaGate(metadata), so written the other way round
            // it reads a map without the marker and stamps the SPECIFICATION's own words AUTHORED.
            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY,
                    com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);
            planner.setAcceptanceCriteria(id, doneWhen);
        }
    }

    /**
     * T6-S: the obligations file's text, or null when the target has none.
     *
     * <p>Read per call rather than cached: it is a small tracked file, and an operator correcting a
     * split mid-run should see the correction take effect rather than on the next boot. Absent is
     * the ordinary case for a target that has not had one generated, and it costs the caller
     * nothing — the derived split runs exactly as before.
     */
    /**
     * The seed obligations closure still has to ask about. A line the operator marked
     * {@code gate: tests} is the test gate's -- which ran above and passed, or closure would not be
     * here -- so it is not put to a model reading the source. When that gate is off it answered
     * nothing, and the line goes back to the model like any other.
     */
    private List<String> uncoveredSeedAtClosure(GoalEntity root, List<String> banked) {
        var requirements = planner.requirements();
        List<String> uncovered = new ArrayList<>(requirements.notAlreadyCoveredVerifiable(banked));
        List<String> testGateLines = new ArrayList<>(requirements.answeredByGate(SeedRequirements.GATE_TESTS));
        // T6-U: a line whose test was written from its wording and accepted is in the suite, so the test gate answers
        // it. One no kept test answers refuses closure before this ({@code derivedRequirementsNoTestAnswers}) while
        // the gate is live; with the gate off it stays a reading, as before.
        if (planner.derivedTests != null) {
            Set<String> accepted = planner.derivedTests.acceptedRequirements();
            List<String> answered = requirements.answeredByGate(SeedRequirements.GATE_DERIVED).stream()
                    .filter(accepted::contains).toList();
            uncovered.removeAll(answered);
            testGateLines.addAll(answered);
        }
        if (testGateLines.isEmpty()) return uncovered;
        if (planner.testRunGate != null && planner.testRunGate.isLive()) {
            log.info("T4-CQ: {} seed obligation(s) answered by the test gate, not by a reading: {}",
                    testGateLines.size(), testGateLines);
        } else {
            uncovered.addAll(testGateLines);
        }
        return uncovered;
    }

    void attempt(GoalEntity root, List<GoalEntity> allSubgoals) {
        if (planner.derivedTests != null && planner.derivedTests.pending()) {
            log.info("T6-U: root closure deferred -- the requirements' tests are still being written");
            return;
        }
        ClosureLedger ledger = closureLedger(allSubgoals);
        if (!ledger.blockers().isEmpty()) {
            recoverBlockers(root, allSubgoals, ledger.blockers());
            return;
        }
        // The gates run in this order, and the first one that refuses ends the attempt.
        if (coverageRefuses(root) || packagingRefuses(root) || bootRefuses(root) || runnablePackagingRepaired()
                || startupWiringRefuses(root) || testsRefuse(root)) return;
        if (criteriaDecided(root, ledger.passingCriteria())) return;
        completeRoot(root, ledger);
    }

    /**
     * What the subgoals' closure checks say: the blockers, how many passed (and of those, how many were subsumed),
     * and the criteria the passing ones bring to the completion verification.
     */
    private record ClosureLedger(List<String> blockers, int passing, int subsumed,
                                 java.util.LinkedHashSet<String> passingCriteria) {}

    private ClosureLedger closureLedger(List<GoalEntity> allSubgoals) {
        List<String> blockers = new ArrayList<>();
        int passing = 0;
        int subsumed = 0;
        int absorbedExtra = 0;
        // T2-EI hierarchical closure: under depth-first, a failed EXTRA-origin subgoal (a nested
        // augmentation — e.g. an unrequested unit-test leaf) must NOT doom the root. The 2026-06-24
        // run died here: a lone GIVEN_UP test leaf became the sole root blocker. Absorb EXTRA
        // failures so closure falls through to the clean branch (which the coverage/next-resource
        // path then drives); REQUIRED failures still block. See [[project-t2ei-design-note]] (P3).
        // T4-BP step 3: the acceptance criteria the ledger counts as done — re-verified against the
        // actual current code below, since banked pass-status can be set optimistically.
        java.util.LinkedHashSet<String> passingCriteria = new java.util.LinkedHashSet<>();
        for (GoalEntity sg : allSubgoals) {
            ClosureCheck check = checkSubgoalClosure(sg);
            // T4-MN: what the ledger does not need, the journal must not require either -- else the kernel refuses
            // the root over a given-up subgoal the ledger let pass or absorbed (FAILED is no fulfilment).
            notRequired(sg, check.passes() && sg.getStatus() == GoalStatus.GIVEN_UP
                    ? "given up, and its closure check passes: " + check.reason()
                    : !check.passes() && planner.isExtraForClosure(sg)
                    ? "not required by the specification (absorbed): " + check.reason() : null);
            if (check.passes()) {
                passing++;
                if (sg.getStatus() == GoalStatus.SUBSUMED) subsumed++;
                // BUILD_FIX goals' done-ness is owned by the deterministic gates: T1-DR closes
                // them when the build goes green, and the package/test gates re-prove build
                // health at this same edge every closure attempt. Their criteria are build-status
                // facts ("mvn compile exits 0") the LLM verifier cannot read from source — feeding
                // them to T4-BP-3 adds only false-block risk, never information.
                boolean gateOwned = sg.getMetadata() != null
                        && com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX.equals(
                                sg.getMetadata().get(com.walpro.autobuilder.run.build.BlockerTypes.METADATA_KEY))
                        // ...except the completion edge's own criteria item, whose criteria are
                        // the requirements this verification exists to check. Skipping them let a
                        // subsumed criteria item take the unmet requirement out of the set.
                        && !com.walpro.autobuilder.run.build.BlockerTypes.isFromCriteriaGate(sg.getMetadata());
                if (gateOwned) continue;
                // Root completion is gated on the SPEC: when the spec offers a traceability
                // signal, only criteria of POSITIVELY spec-bound goals count toward root completion.
                // Run 11 (2026-07-04): a planner-authored structural stepping-stone ("Create …
                // package", origin-stamped required, T4-BT binding UNKNOWN) carried the
                // state-snapshot criterion "No classes or files are present in the package yet" —
                // unconfirmable once code existed — and walled T4-BP-3 for the rest of the run.
                // The same wording as a spec-traceable requirement (e.g. "no data is written to
                // disk" on an endpoint goal) stays in the set — traceability, not wording, is the
                // discriminator. Self-gated: a spec with no signal keeps today's collect-all
                // (completion re-verification must not go vacuous on non-REST specs).
                if (planner.specTraceability != null && planner.specification() != null
                        && planner.specTraceability.hasTraceabilitySignal(planner.specification())
                        && planner.specTraceability.classify(planner.specification(), sg) != SpecTraceability.Binding.REQUIRED) {
                    continue;
                }
                Object raw = sg.getMetadata() != null ? sg.getMetadata().get("acceptanceCriteria") : null;
                if (raw instanceof List<?> l) {
                    for (int ci = 0; ci < l.size(); ci++) {
                        Object c = l.get(ci);
                        // Spec-grounding (run 19): AUTHORED criteria never join the completion-
                        // verification set — re-verifying an invented requirement at the root
                        // edge is exactly how a false ✗ on it walls the whole run.
                        if (c != null && !planner.isAuthoredCriterion(sg, ci + 1)) passingCriteria.add(c.toString());
                    }
                }
            } else if (planner.isExtraForClosure(sg)) {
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
        return new ClosureLedger(blockers, passing, subsumed, passingCriteria);
    }

    /** Sets or clears the mark that publishes {@code sg} to the journal as an optional subgoal (null: required). */
    private static void notRequired(GoalEntity sg, String why) {
        if (sg.getMetadata() == null) return;
        if (why == null) sg.getMetadata().remove(GoalPlannerService.NOT_REQUIRED_KEY);
        else sg.getMetadata().put(GoalPlannerService.NOT_REQUIRED_KEY, why);
    }

    /** Coverage: the entry point and every endpoint the specification names exist (T4-CV, T2-EI D2). */
    private boolean coverageRefuses(GoalEntity root) {
        // T2-EI (D2, P5): the deterministic half of the coverage invariant, ahead of every
        // LLM gate. Spec-named endpoints (intended, from the root description) are compared
        // against the output's request mappings (built, derived live from the sources) — a
        // spec-named endpoint with no mapping refuses closure and becomes a work item. This
        // is the check false completion #2 lacked: the ledger was clean because resources 2-3
        // were never planned, and the LLM coverage reviewer timed out. No LLM, no paraphrase
        // minting; the query abstains when the spec names no endpoints or the built set
        // cannot be grounded (see EndpointSurfaceQuery).
        if (planner.endpointSurfaceQuery != null) {
            Map<String, String> output = planner.outputNow();
            // T4-CV: an artifact that cannot START cannot serve any endpoint the spec names,
            // so the entry-point gap is raised in the SAME pass and listed first. Six recorded
            // runs ended `Unable to find main class` with a compiling, endpoint-bearing tree —
            // including 2026-07-27_19-37-42, which spent 65 cycles and 10 merges and never
            // wrote one. Nothing in the loop required it: PackageGate sits behind this very
            // check, the T2-EQ halt-edge rescue only covers halt terminals (that run hit the
            // deadline), and PreservedArtifactService decides "required" retrospectively.
            // Abstains when the output cannot be seen — absence of evidence is not a gap.
            List<String> missingEndpoints = new java.util.ArrayList<>();
            boolean entryPointMissing = output != null && !output.isEmpty()
                    && planner.endpointSurfaceQuery.specRequiresRunnableArtifact(planner.specification())
                    && !com.walpro.autobuilder.build.EntryPointScan.hasJavaEntryPointInSources(output);
            if (entryPointMissing) {
                missingEndpoints.add(
                        com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM);
            }
            missingEndpoints.addAll(planner.endpointSurfaceQuery.missingEndpointWorkItems(
                    planner.specification(), output));
            if (!missingEndpoints.isEmpty()) {
                CoverageReviewResult injected = planner.workItems().injectCoverageGaps(root, missingEndpoints);
                if (!injected.injected().isEmpty()) {
                    // The work item's done-when is the mapping's existence — declared as a
                    // criterion so promotion never falls back to description-as-criterion
                    // (the description embeds "no request mapping … exists", a defect
                    // statement that is unconfirmable once the endpoint is built; run 11
                    // carried it into the completion set and walled T4-BP-3).
                    for (String id : injected.injectedIds()) {
                        GoalEntity workItem = planner.goalMap.get(id);
                        if (workItem == null) continue;
                        if (com.walpro.autobuilder.build.EntryPointScan
                                .MISSING_ENTRY_POINT_WORK_ITEM.equals(workItem.getDescription())) {
                            planner.setAcceptanceCriteria(id, List.of(
                                    com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION));
                            continue;
                        }
                        planner.endpointSurfaceQuery.endpointFromWorkItem(workItem.getDescription())
                                .ifPresent(e -> planner.setAcceptanceCriteria(id,
                                        planner.coverageItemCriteria(e, planner.specification())));
                    }
                    if (entryPointMissing) {
                        log.warn("T4-CV: root closure blocked — the specification names endpoints but no"
                                + " application source declares an entry point; injected as a work item");
                        planner.recordClosureRefusal("T4-CV", root.getId(),
                                "the specification names endpoints but no application source"
                                + " declares an entry point", List.of());
                    }
                    log.warn("T2-EI D2: root closure blocked — {} coverage gap(s) injected as work items: {}",
                            injected.injected().size(), injected.injected());
                    planner.recordClosureRefusal("T2-EI", root.getId(),
                            injected.injected().size() + " endpoint coverage gap(s)", List.of());
                    return true;
                }
                planner.refuseClosureUnrepairable("T2-EI D2", missingEndpoints.size() + " missing endpoint(s)");
                return true;
            }
        }
        return false;
    }

    /** Packaging: the artifact packages, after the deterministic test-dependency repairs (T4-AN-8, T4-BN-3). */
    private boolean packagingRefuses(GoalEntity root) {
        // T4-AN-8: the compile-only probes never check that the artifact is a startable
        // application (no criterion names the entry point). One package-level build at the
        // completion edge; a failure is injected as a work item instead of completing. If
        // the injected subgoal later goes GIVEN_UP with unmet criteria, the ledger above
        // blocks closure honestly — no special handling needed.
        if (planner.packageGate != null) {
            String cycleId = planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge";
            java.util.Optional<String> packagingFailure = planner.packageGate.verifyPackageable(cycleId);
            // T4-BN-3 at the live edge: the packaging step compiles test sources (its
            // -DskipTests skips only execution), so a missing test dependency first fails
            // HERE — the in-cycle consult never fires (main-compile-only probe). Apply the
            // deterministic pom fix and re-verify once before handing the failure to the
            // LLM as a work item (2026-07-02 run 2: closure reached 0 required blockers,
            // then churned to a T2-CB halt on `cannot find symbol: class Test`).
            if (packagingFailure.isPresent() && packagingFailure.get().contains("src/test/")
                    && planner.packageGate.repairTestDependency(cycleId)) {
                // The live package supplies the archive that the subsequent boot gate will use.
                packagingFailure = planner.packageGate.verifyPackageable(cycleId);
                if (packagingFailure.isEmpty()) {
                    log.info("T4-BN-3: packaging failure cleared by adding the test dependency — closure proceeds");
                }
            }
            // T4-BN-3 slice 2: on a goal whose spec never asked for tests, a packaging failure
            // confined to test sources gets the deterministic removal path after the injected
            // work item's repair round fails — runs 2/16/17 all died in this trap with the
            // removal option offered only as prose the model never took (run 17: false give-up
            // on a runtime-correct artifact). The quarantine component owns the repair-round
            // discipline; test-requiring specs never reach it.
            if (packagingFailure.isPresent() && planner.brokenTestQuarantine != null
                    && packagingFailure.get().contains("src/test/")
                    && !packagingFailure.get().contains("src/main/")
                    && !com.walpro.autobuilder.run.build.TestRequirement.statedIn(planner.specification())) {
                List<String> quarantined = planner.brokenTestQuarantine.recordBlockedVisit(
                        root.getId(), packagingFailure.get(),
                        planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge");
                if (!quarantined.isEmpty()) {
                    packagingFailure = planner.packageGate.verifyPackageable(
                            planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge");
                    if (packagingFailure.isEmpty()) {
                        log.info("T4-BN-3: packaging failure cleared by quarantining {} unrequested "
                                + "non-compiling test source(s) — closure proceeds", quarantined.size());
                    }
                }
            } else if (packagingFailure.isEmpty() && planner.brokenTestQuarantine != null) {
                planner.brokenTestQuarantine.reset(root.getId());
            }
            if (packagingFailure.isPresent()) {
                return refuseWithRepair(root, "T4-AN-8", packagingFailure.get(),
                        "[BUILD_FIX] Make the application packageable and startable — packaging failed: "
                                + packagingFailure.get(), true, id -> {
                            // Same blob-becomes-criterion guard as the T4-BP-3 injection below: the
                            // done-when is the requirement, not the captured build output. The package
                            // gate re-checks it deterministically at every closure attempt.
                            planner.setAcceptanceCriteria(id, List.of(
                                    "The project packages into a startable application artifact without build errors"));
                            // T4-CC: acceptance of fixes on this work item is decided by re-running
                            // this gate, not by the LLM evaluator's opinion.
                            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, com.walpro.autobuilder.run.build.BlockerTypes.GATE_PACKAGE);
                        }, List.of());
            }
        }
        return false;
    }

    /** Boot: the packaged artifact starts, serves, and passes its executable criteria (T4-BV, T4-CU, T4-DO). */
    private boolean bootRefuses(GoalEntity root) {
        // T4-BV: execution observation. Packaging + compiling prove nothing about runtime — the
        // 2026-07-02/03 fulfilled artifacts passed every static gate while their spec-named
        // endpoints were unreachable in the running application, and false completion #2's
        // jar died at launch. Boot the freshly packaged artifact once and probe the spec's
        // parameterless GET endpoints live; a startup crash or a dead endpoint becomes a
        // work item instead of a completion. Runs right after the package gate so the
        // artifact under observation is the one just packaged.
        if (planner.bootGate != null) {
            // T4-CU: the gate also executes the tree's SPEC-bound acceptance criteria against
            // the artifact it just booted. Run 2026-07-27_16-41-48 closed with the criterion
            // "POST /books with invalid input returns HTTP 400" marked ✓ by the evaluator and
            // no validation anywhere in the artifact — a claim about runtime behaviour that
            // only a request can settle.
            // T4-DB: this is THE completion edge — the one call site of four that is not
            // inside a cycle — so the model fallback is permitted here and nowhere else.
            // T4-CY measured that path costing 29.5 and 14.9 minutes of a 90-minute run when
            // called per cycle, and recorded that it is "affordable at the completion edge".
            // Roughly 15 of 18 remaining abstentions need one thing the deterministic path
            // cannot supply: a request body the application will accept.
            java.util.Optional<String> bootFailure = planner.bootGate.verifyBootsAndServes(
                    planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge",
                    planner.specification(),
                    planner.specBoundBehaviouralCriteria(),
                    true);
            if (bootFailure.isPresent()) {
                // T4-DO (reachability, 2026-08-28): this branch is NOT where the repair earns
                // its keep. Run 2026-08-28_20-37-30 produced `no main manifest attribute` — the
                // exact defect — and T4-DO fired zero times, because the run stalled at 29
                // cycles with 0 closure attempts and 0 boot-gate runs. **A run whose artifact
                // cannot run is precisely the run that stalls before closure**, so gating the
                // repair here makes it unreachable for the case it exists for.
                //
                // ⚠ CORRECTED 2026-09-21: this comment used to claim the check "now also runs
                // after the package gate", pointing at the second call further down. Both call
                // sites are inside THIS method, so the 2026-08-28 fix moved the call within
                // the unreachable region rather than out of it, and the ticket recorded it as
                // fixed. Run 2026-09-21_00-32-59 measured the consequence: thirty minutes with
                // an unlaunchable jar, closure_attempts=0, this repair firing zero times. The
                // real per-cycle route is now the boot gate's own T1-GD branch; both calls
                // here remain as the closure-edge backstop for runs that DO get here, which is
                // how clitarget exercised it.
                // Before asking the MODEL to make the artifact runnable, check whether
                // the answer is deterministic. A jar with no Main-Class cannot run and the
                // sources say what it should run; that repair needs no model and no ecosystem
                // table. Measured cause of the 2026-08-28 regression series, where packaging
                // appeared in 0 / 1 / 1 of three runs on one seed and `boot-failed` landed in
                // exactly the run that lacked it. Abstains whenever the project has already
                // answered — a jar declaring an entry point, or sources naming no single one.
                if (planner.applyRunnablePackagingRepair()) {
                    log.warn("T4-DO: root closure blocked — the packaged artifact could not run; "
                            + "declared its entry point deterministically. Next cycle rebuilds.");
                    planner.recordClosureRefusal("T4-DO", root.getId(),
                            "the packaged artifact could not run", List.of());
                    return true;
                }
                // T4-DD item 3: the imperative must not re-assert a completion model the artifact may not
                // have — the gate's own summary already says what running it revealed, and on a target that
                // terminates by design "start and serve the specified endpoints" was an instruction to
                // build a network surface the specification never asked for.
                return refuseWithRepair(root, "T4-BV", bootFailure.get(),
                        "[BUILD_FIX] Make the packaged application behave as the specification states when run — "
                                + bootFailure.get(), true, id -> {
                            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, com.walpro.autobuilder.run.build.BlockerTypes.GATE_BOOT);
                            // T4-DW: the claim is that the packaged artifact does not run as the
                            // specification states, so only a launch that served cleanly retires it.
                            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.BOOT_CLAIM_KEY, com.walpro.autobuilder.run.build.BlockerTypes.CLAIM_SERVES);
                        }, List.of());
            }
        }
        return false;
    }

    /** T4-DO: an artifact that could not run had its entry point declared; the next cycle rebuilds. */
    private boolean runnablePackagingRepaired() {
        // T4-DO: reached when the boot gate did not block — it abstained, is disabled, or
        // found no fresh artifact — so the packaging question still has to be asked before the
        // root may close. Repair here and block this cycle; the next package gate rebuilds
        // against the repaired pom.
        //
        // ⚠ This is NOT the early route it was written as. The original comment read "a jar
        // exists as soon as packaging succeeds, which is many cycles before any closure
        // attempt" — but reaching this line IS a closure attempt, so on a run that never gets
        // here the repair never fires. That route is the boot gate's T1-GD branch.
        if (planner.applyRunnablePackagingRepair()) {
            log.warn("T4-DO: the packaged artifact could not run; declared its entry point "
                    + "deterministically at the packaging edge. Next cycle rebuilds.");
            return true;
        }
        return false;
    }

    /** Startup wiring: the static injection forecast finds no unresolved dependency (T4-CX, T4-BW). */
    private boolean startupWiringRefuses(GoalEntity root) {
        // T4-CX: the static injection-wiring FORECAST, now that the gate which measures the
        // same property by starting the artifact has had its turn. It used to be the last step
        // of the package gate, where it blocked closure before anything booted — in run
        // 2026-07-27_22-48-26 the package gate passed 4x, this forecast blocked each time, the
        // boot gate ran 0 times, and the criterion probes riding it never executed. Reached
        // here only when the boot gate did not block, which includes the paths where it
        // abstains (disabled, no artifact, artifact older than sources) — so an unstartable
        // artifact still cannot complete the root unobserved.
        if (planner.packageGate != null) {
            java.util.Optional<String> wiringFailure = planner.packageGate.predictedStartupWiringFailure();
            if (wiringFailure.isPresent()) {
                return refuseWithRepair(root, "T4-BW", wiringFailure.get(),
                        "[BUILD_FIX] Make the application startable — " + wiringFailure.get(), true,
                        id -> planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, com.walpro.autobuilder.run.build.BlockerTypes.GATE_PACKAGE),
                        List.of());
            }
        }
        return false;
    }

    /** Tests: the project's tests run and pass, and exist when the specification asks for them (T4-AN-2). */
    private boolean testsRefuse(GoalEntity root) {
        // T4-AN-2: tests compile under the package gate but are never executed — the first
        // verified-packageable fulfilled artifact (2026-06-12 18:00) had 7+ failing tests.
        // Same once-per-completion-claim discipline as the package gate above.
        if (planner.testRunGate != null) {
            // T4-AN-2b: when the goal spec itself calls for tests, their absence blocks closure —
            // otherwise `mvn test` passes vacuously and a test-required goal completes with zero
            // tests (observed 2026-06-22).
            boolean testsRequired = com.walpro.autobuilder.run.build.TestRequirement.statedIn(planner.specification());
            // T6-T: a run of the tree itself -- it is also the baseline candidates are compared with
            java.util.Optional<String> testFailure = planner.testRunGate.runOnTree(
                    planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge",
                    testsRequired);
            if (testFailure.isPresent()) {
                // Run 2 (2026-07-03) churned to a T2-CB halt on this work item: the model had
                // authored a hollow test unprompted (test infrastructure never initialized),
                // could not repair it across 5 gate blocks, and repair was the only offered
                // resolution. When the goal itself never asked for tests, removing broken
                // self-authored test sources is an honest resolution — the T4-AN-2b guard
                // still blocks ABSENCE whenever the spec requires tests, so this wording
                // cannot open a delete-the-tests path on test-requiring goals.
                String resolutionHint = testsRequired
                        ? ""
                        : " (repair is preferred; since the goal specification does not call for"
                                + " automated tests, removing test sources that cannot be made to"
                                + " pass is also an acceptable resolution)";
                return refuseWithRepair(root, "T4-AN-2", testFailure.get(),
                        GoalPlannerService.TEST_SUITE_WORK_ITEM + testFailure.get() + resolutionHint, true, id -> {
                            // Same blob-becomes-criterion guard as the T4-BP-3 injection below; the
                            // test gate re-checks the requirement deterministically at closure.
                            planner.setAcceptanceCriteria(id, List.of("The project's own automated test suite passes"));
                            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, com.walpro.autobuilder.run.build.BlockerTypes.GATE_TEST);
                        }, List.of());
            }
        }
        return false;
    }

    /**
     * A gate refused closure: its repair becomes a work item, prepared by {@code prepare}, and the refusal is recorded
     * with the criteria it names. When no work item can be injected, because the same repair was already given up,
     * the refusal is unrepairable (T4-DK). Either way the attempt ends here, so this returns true.
     *
     * @param gateObservation whether the work item records a gate's own observation
     */
    private boolean refuseWithRepair(GoalEntity root, String gate, String failure, String workItem, boolean gateObservation,
                                     java.util.function.Consumer<String> prepare, List<String> refutedCriteria) {
        CoverageReviewResult injected = planner.workItems().injectCoverageGaps(root, List.of(workItem), gateObservation);
        if (injected.injected().isEmpty()) {
            planner.refuseClosureUnrepairable(gate, failure);
            return true;
        }
        injected.injectedIds().forEach(prepare);
        log.warn("{}: root closure blocked — {}; work item injected", gate, failure);
        planner.recordClosureRefusal(gate, root.getId(), failure, refutedCriteria);
        return true;
    }

    /**
     * Criteria: the passing criteria and the seed's obligations, verified against the current code (T4-BP-3, T4-DK,
     * T4-DT, T4-CQ, T6-T). True when this step decided the attempt, by refusing it or by completing the root.
     */
    private boolean criteriaDecided(GoalEntity root, java.util.LinkedHashSet<String> passingCriteria) {
        // T4-BP step 3: positive corroboration. The gates above prove the artifact compiles
        // and its tests pass; closure otherwise trusts each subgoal's BANKED criteria pass-
        // status, which score-based / #NoDiff promotion can set without verifying the final
        // code — so a hollow artifact (stub bodies, uncomputed values) reached a false COMPLETED
        // (2026-06-16). Re-verify the passing criteria against the code that exists NOW, via the
        // LLM's pattern recognition (criterion-by-criterion, not the coverage gate's leading
        // "is this gap implemented?"). Digest-cached + call-counted (cost measured, not guessed);
        // conservative — abstains on no observation, blocks only on a confirmed-unconfirmed criterion.
        // T4-CQ: the SEED's obligations are checked even when no banked criterion survives.
        // This gate used to run only with passing criteria in hand, so a run whose subgoal
        // criteria were all stamped AUTHORED -- the first adopted project, whose objective is
        // written entirely as obligations -- closed GOAL_FULFILLED with one of seven routes
        // tested and the seed never consulted (run 2026-09-24_12-09-57). Having no evidence
        // must not be the one case that skips the check.
        boolean seedObligationsToCheck = planner.criteriaVerificationService != null && passingCriteria.isEmpty()
                && !uncoveredSeedAtClosure(root, List.of()).isEmpty();
        if (planner.criteriaVerificationService != null && (!passingCriteria.isEmpty() || seedObligationsToCheck)) {
            Map<String, String> output = planner.outputNow();
            // T4-DK (open half): hand the SEED's own obligations to the same verifier. Closure
            // used to check only the banked criteria of surviving subgoals, so a requirement
            // whose subgoal was given up or subsumed left the ledger unchecked — which is how
            // run 2026-08-28_05-27-49 completed a flight simulator with a placeholder renderer
            // and no HUD. Requirements already covered by a banked criterion are skipped, so
            // the verifier is not asked the same question twice.
            List<String> toVerify = new ArrayList<>(passingCriteria);
            // T6-T: a banked criterion that restates a rule: line guides the work and never blocks it -- the
            // obligations file says so, and the root's own obligations already leave rule lines out.
            List<String> rules = planner.requirements().rules();
            // T4-EC slice 5: a claim held as a conflict, or set aside by a decision, is no requirement to verify.
            toVerify.removeIf(c -> planner.purpose().linesOut().contains(c.strip()));
            List<String> restated = toVerify.stream().filter(c -> SeedRequirements.restatesRule(c, rules)).toList();
            if (!restated.isEmpty()) {
                toVerify.removeAll(restated);
                log.info("T6-T: {} banked criterion(s) restate a rule: line -- they guide the work, closure does not"
                        + " check them: {}", restated.size(), String.join("; ", restated));
            }
            List<String> uncoveredSeed = uncoveredSeedAtClosure(root, toVerify);
            if (!uncoveredSeed.isEmpty()) {
                log.info("T4-DK: {} seed requirement(s) are covered by no banked criterion — "
                        + "verifying them against the artifact too", uncoveredSeed.size());
                toVerify.addAll(uncoveredSeed);
            }
            // T4-DT: offer the SPECIFICATION's own obligations to the EXECUTION probe before
            // asking a model to read the source for them.
            //
            // The seed's worked example is a seed requirement, and seed requirements reached
            // only `verifyCompletion` — a model reading the parser. Run 2026-09-10_21-46-44
            // closed GOAL_FULFILLED at 15/19 with that model calling "a file containing
            // a,"b,c","d""e" is parsed into one row with three fields" satisfied; running the
            // artifact reports two. The oracle for that claim was in the seed the whole time.
            //
            // Where the probe speaks it OUTRANKS the reading, because it ran the tool. Where it
            // abstains — no packageable artifact, nothing exercisable — nothing changes and the
            // model is asked exactly as before.
            Optional<String> refutedByExecution = refuteUncoveredSeedByExecution(root, uncoveredSeed);
            if (refutedByExecution.isPresent()) {
                log.warn("T4-DT: root closure REFUSED by the running artifact — {}",
                        refutedByExecution.get());
                injectExecutionRefutation(root, refutedByExecution.get(), uncoveredSeed);
                return true;
            }
            // T4-CQ: an obligation naming an entry point is answered by the test sources before a
            // model is asked: run 2026-09-25_04-35-01 closed GOAL_FULFILLED at 6/11 after the
            // verifier marked all 26 requirements met, "a test must assert what the entry point
            // returns" among them, over a test that asserted only that a string came back. Only
            // ever a refusal; a met check still goes to the verifier. The SEED's obligations only:
            // a planner criterion naming a controller method is met on a web target by a request,
            // which never calls the method, and judging it here would wall a correct run.
            java.util.Map<String, com.walpro.autobuilder.build.EntryPointAssertions.Finding> unasserted =
                    com.walpro.autobuilder.build.EntryPointAssertions.unmet(
                            planner.requirements().verifiableObligationsOrSplit(),
                            output);
            if (!unasserted.isEmpty() && planner.protectedPaths != null && output.containsKey("pom.xml")
                    && planner.protectedPaths.coversMavenTestTrees(planner.fileService.getRootDir().resolve("output"))) {
                String reason = "closure requires a Java test that calls an entry point and asserts its return value,"
                        + " but the operator protects all Maven test sources: " + unasserted.values().stream()
                        .map(com.walpro.autobuilder.build.EntryPointAssertions.Finding::describe)
                        .distinct().limit(5).collect(Collectors.joining("; "));
                planner.recordClosureRefusal("T4-CQ", root.getId(), reason, new ArrayList<>(unasserted.keySet()));
                planner.unanswerableAtClosure = reason;
                return true;
            }
            // T4-CQ: and where a test already calls the entry point, OBSERVE what it returns, so the
            // work item carries the value to assert instead of asking the model to guess it.
            String observedValues = "";
            if (!unasserted.isEmpty() && planner.valueObservationProbe != null) {
                var observations = planner.valueObservationProbe.observe(unasserted, output,
                        planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "closure");
                if (!observations.isEmpty()) {
                    observedValues = " Observed by running the existing tests: " + observations.stream()
                            .map(com.walpro.autobuilder.build.ValueObservationProbe.Observation::describe)
                            .reduce((a, b) -> a + "; " + b).orElse("") + ".";
                }
            }
            final String observedSuffix = observedValues;
            var completionVerification = unasserted.isEmpty()
                    ? planner.criteriaVerificationService.verifyCompletion(planner.specification(), toVerify, output)
                    : com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.blocked(
                            unasserted.size() + " obligation(s) name an entry point no test calls and value-asserts: "
                                    + unasserted.values().stream().map(
                                            com.walpro.autobuilder.build.EntryPointAssertions.Finding::describe)
                                            .distinct().limit(5).reduce((a, b) -> a + "; " + b).orElse("")
                                    + ". To learn a value you do not know, assert your best guess with an equality"
                                    + " assertion: the test run reports what the code actually returned ('but was'),"
                                    + " and that is the value to assert." + observedSuffix,
                            new ArrayList<>(unasserted.keySet()));
            if (!unasserted.isEmpty()) {
                log.warn("T4-CQ: root closure refused by the test sources -- {}", completionVerification.unconfirmed().orElse(""));
            }
            if (!completionVerification.answered()) {
                log.warn("T4-BP-3: completion verification gave no verdict (no answer, or criteria it could not settle"
                        + " on whole files) — deferring completion; an unanswered check must not complete the root");
                return true;
            }
            java.util.Optional<String> unconfirmed = completionVerification.unconfirmed();
            if (unconfirmed.isEmpty() && !completionVerification.outsideTree().isEmpty()) {
                // T6-T: everything this tree can answer is confirmed; what is left asks only for files the tree does
                // not have (rule-extraction run 2026-10-19_01-35-23: measurements of another repository copied
                // from the ticket deferred every closure for an hour). Close only on the objective met by the
                // project's own tests, and name them open; without that, defer as before.
                if (planner.objectiveMetClosure == null || !planner.objectiveMetClosure.objectiveMet()) {
                    log.warn("T6-T: {} criterion(s) cannot be judged in this tree and the objective is not met by the"
                            + " project's own tests -- deferring completion: {}", completionVerification.outsideTree().size(),
                            String.join("; ", completionVerification.outsideTree()));
                    return true;
                }
                String reason = ObjectiveMetClosure.outsideTreeReason(completionVerification.outsideTree());
                if (!completeRootUnlessUnanswerable(root)) return true;
                if (planner.markGoalCompleted(root.getId(), "root goal satisfied: " + reason) instanceof MarkCompletedResult.Completed) {
                    log.info("T2-DR: root '{}' marked COMPLETED — {}", root.getId(), reason);
                }
                return true;
            }
            if (unconfirmed.isPresent() && planner.objectiveMetClosure != null && planner.objectiveMetClosure.objectiveMet()
                    && planner.objectiveMetClosure.allStalled(completionVerification.unconfirmedCriteria())) {
                String reason = ObjectiveMetClosure.reason(completionVerification.unconfirmedCriteria());
                if (!completeRootUnlessUnanswerable(root)) return true;
                if (planner.markGoalCompleted(root.getId(), "root goal satisfied: " + reason) instanceof MarkCompletedResult.Completed) {
                    log.info("T2-DR: root '{}' marked COMPLETED — {}", root.getId(), reason);
                }
                return true;
            }
            if (unconfirmed.isPresent()) {
                // The work item's done-when is the actual unmet criteria. Left criteria-less,
                // promotion declares the log-text description above as the criterion and the
                // next verification blocks on the blob itself — recursively re-injecting
                // (run 4, 2026-07-03: verification #4 blocked on verification #1's work item).
                // The criteria this gate could not confirm ARE known here, so this gate
                // attributes too -- it is the only other one that judges criteria.
                return refuseWithRepair(root, "T4-BP-3", unconfirmed.get(),
                        "[BUILD_FIX] Implement the unconfirmed acceptance criteria against the current code — "
                                + unconfirmed.get(), false, id -> {
                            // The criteria on this item are the SPECIFICATION's unmet requirements,
                            // not build-status facts — stamped so the three sites that read the
                            // [BUILD_FIX] tag as "gate-owned build health" can tell them apart.
                            // Unstamped, a COMPILE_OK observation retired this item 48 seconds
                            // after it was raised (run 2026-08-30_00-06-00) and the root completed
                            // with the multi-line-row requirement still unmet.
                            //
                            // ⚠ MARKER FIRST, CRITERIA SECOND, AND THE ORDER IS THE WHOLE POINT.
                            // setAcceptanceCriteria stamps the per-criterion binding, and that
                            // stamp asks isFromCriteriaGate(metadata). Written the other way round
                            // the guard read a map that did not carry the marker yet, concluded
                            // "gate-owned BUILD_FIX", and stamped the SPECIFICATION's own words
                            // AUTHORED — observed in run 2026-09-09_23-39-58 on "GET /books/{id}
                            // returns HTTP 404 when the book is absent", which the seed states
                            // verbatim. A correct guard consulted before its input exists is an
                            // absent guard.
                            planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY, com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);
                            planner.setAcceptanceCriteria(id, completionVerification.unconfirmedCriteria());
                        }, completionVerification.unconfirmedCriteria());
            }
        }
        return false;
    }

    /** Every gate passed: the root completes, unless what is left cannot be answered in this tree (T6-T). */
    private void completeRoot(GoalEntity root, ClosureLedger ledger) {
        String rationale = "closure ledger clear: " + ledger.passing() + " subgoal(s) accounted for"
                + (ledger.subsumed() > 0 ? " (" + ledger.subsumed() + " subsumed)" : "");
        // T6-T: criteria let go earlier are banked as met once their work item is fulfilled, so the ledger
        // reads clear; the reason still names them (rung1 run 2026-10-19_19-40-28 said "ledger clear").
        if (planner.objectiveMetClosure != null && !planner.objectiveMetClosure.stalledCriteria().isEmpty()) {
            rationale += "; let go earlier with the objective met by the project's own tests, open: "
                    + String.join("; ", planner.objectiveMetClosure.stalledCriteria());
        }
        if (!completeRootUnlessUnanswerable(root)) return;
        if (planner.markGoalCompleted(root.getId(), "root goal satisfied: " + rationale) instanceof MarkCompletedResult.Completed) {
            log.info("T2-DR: root '{}' marked COMPLETED — {}", root.getId(), rationale);
        }
    }

    /** Required subgoals block closure: reopen what can still be worked, else give up the root. */
    private void recoverBlockers(GoalEntity root, List<GoalEntity> allSubgoals, List<String> blockers) {
        // Run 18 (2026-07-06): a COMPLETED blocker whose banked criteria disagree with its
        // own completion claim is a CONTRADICTION, not exhausted work — the #NoDiff
        // promotion had raced ahead of its criteria check, and the ✗ recorded seconds later
        // never became a work item. Giving the root up on it abandons work the loop never
        // retried (false give-up #4, on an artifact whose "unmet" behaviour ground-truthed
        // as working). Same rule as the T1-FG twin reopen: a deterministic contradiction of
        // a completion claim reopens the goal; the retry/division/give-up ladder then owns
        // it. One reopen per goal — a second contradiction means promote-falsely/reopen
        // cycling, and the give-up below is then the honest terminal.
        int reopened = reopenClosedButUnmetBlockers(allSubgoals);
        if (reopened > 0) {
            log.warn("T2-DR: {} closed-but-unmet blocker(s) reopened for rework instead of giving up the root", reopened);
            return;
        }
        int moved = reopenGivenUpBlockersTheSuiteMovedPast(allSubgoals);
        if (moved > 0) {
            log.warn("T2-DR: {} given-up blocker(s) reopened -- the operator's suite has improved since they were "
                    + "given up -- instead of giving up the root", moved);
            return;
        }
        String rationale = blockers.size() + " subgoal(s) blocking closure";
        planner.markGoalGivenUp(root.getId(), "root goal exhausted: " + rationale);
        log.warn("T2-DR: root '{}' marked GIVEN_UP — {}; blockers={}",
                root.getId(), rationale, blockers);
        if (planner.currentCycleContext != null) {
            planner.currentCycleContext = planner.currentCycleContext.withGoalExhaustedReason("root-given-up");
        }
    }

    /**
     * Run 18: reopens COMPLETED subgoals that block root closure because their banked criteria
     * contain an unmet entry — the completion claim and the bank contradict each other, so the
     * completion is unproven and the work goes back to the ladder. The journal's reopen clears
     * the goal's bank (T4-MN: reopened work earns its closure again,
     * GoalEntityMapping.applyCommittedStatus), as the T1-FG twin reopen does; the run-9
     * oscillation is held by the shared {@code closureEdgeReopens} counter -- one reopen per
     * goal, then the give-up below.
     */
    private int reopenClosedButUnmetBlockers(List<GoalEntity> allSubgoals) {
        int reopened = 0;
        for (GoalEntity sg : allSubgoals) {
            if (sg.getStatus() != GoalStatus.COMPLETED) continue;
            ClosureCheck check = checkSubgoalClosure(sg);
            if (check.passes()) continue;
            Object prior = sg.getMetadata().get("closureEdgeReopens");
            if (prior instanceof Number n && n.intValue() >= 1) continue;
            planner.recordGoalDisposition(sg, GoalDisposition.REOPENED, List.of(), check.reason());
            sg.getMetadata().put("closureEdgeReopens", 1);
            reopened++;
            // First reopen of a goal is a convergence-brake observation, same class as the T1-FG reopen.
            planner.workItems().countClosureEdgeReopen();
            log.warn("T2-DR: COMPLETED blocker [{}] contradicts its banked criteria ({}) — reopened for rework", sg.getId(), check.reason());
            try {
                planner.goalGraphService.save(sg);
            } catch (Exception e) {
                log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", sg.getId(), e.getMessage());
            }
        }
        if (reopened > 0) {
            planner.persist();
            if (planner.currentCycleContext != null) {
                planner.currentCycleContext = planner.currentCycleContext.issueRequest(
                        com.walpro.autobuilder.run.ChannelRequest.of(
                                BasicSignals.REPLAN_REQUESTED, 1.0, "closed-but-unmet-reopen",
                                com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
            }
        }
        return reopened;
    }

    /**
     * T6-T: reopen, once, a given-up blocker whose tree the operator's suite has moved past since.
     *
     * <p>Field52 run 1: the GrindDetector skeleton item was given up at 18:50 after 49 minutes in which
     * the suite never moved (13 candidates, all 6 failing). At 18:52 a sibling's merge took the suite
     * from 6 failing to 4, and seconds later the root was given up because of that one item -- judged on
     * a tree that no longer existed. A give-up is a verdict about the tree it was reached on; when the
     * operator's own measure says the tree has improved since, the verdict is stale, and the item gets
     * one more pass on the new tree (with its stagnation history cleared -- the T2-EI retry budget is
     * already refreshed by the merge). Once only: a second give-up after the suite moved again is the
     * honest end, as for the closed-but-unmet reopen above.
     */
    private int reopenGivenUpBlockersTheSuiteMovedPast(List<GoalEntity> allSubgoals) {
        if (!planner.reopenWhenSuiteMoved || planner.suiteMeasure == null) return 0;
        com.walpro.autobuilder.run.build.TreeTestMeasure now = planner.suiteMeasure.ofTree();
        if (now == null) return 0;
        int reopened = 0;
        for (GoalEntity sg : allSubgoals) {
            if (sg.getStatus() != GoalStatus.GIVEN_UP) continue;
            Object compiles = sg.getMetadata().get(GoalPlannerService.SUITE_AT_GIVE_UP_COMPILES);
            Object failing = sg.getMetadata().get(GoalPlannerService.SUITE_AT_GIVE_UP_FAILING);
            if (!(compiles instanceof Boolean c) || !(failing instanceof Number f)) continue;
            com.walpro.autobuilder.run.build.TreeTestMeasure atGiveUp =
                    new com.walpro.autobuilder.run.build.TreeTestMeasure(c, f.intValue());
            if (!atGiveUp.worseThan(now)) continue;
            if (planner.getGoalMetadataInt(sg, GoalPlannerService.SUITE_MOVED_REOPENS) >= 1) continue;
            if (checkSubgoalClosure(sg).passes()) continue;
            planner.recordGoalDisposition(sg, GoalDisposition.REOPENED, List.of(), "The published suite has improved");
            sg.getMetadata().put(GoalPlannerService.SUITE_MOVED_REOPENS, 1);
            sg.getMetadata().put("cumulativeStagnatingCycles", 0);
            reopened++;
            planner.workItems().countClosureEdgeReopen();
            log.warn("T2-DR: given-up blocker [{}] reopened -- {} when it was given up, {} now", sg.getId(),
                    atGiveUp.describe(), now.describe());
            try {
                planner.goalGraphService.save(sg);
            } catch (Exception e) {
                log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", sg.getId(), e.getMessage());
            }
        }
        if (reopened > 0) planner.persist();
        return reopened;
    }

    /**
     * T2-DR: outcome of the closure check for one subgoal. {@code passes} means the
     * subgoal does not block root closure; {@code reason} is populated either way for
     * logging.
     */
    private record ClosureCheck(boolean passes, String reason) {
        static ClosureCheck pass(String reason) { return new ClosureCheck(true, reason); }
        static ClosureCheck block(String reason) { return new ClosureCheck(false, reason); }
    }

    private ClosureCheck checkSubgoalClosure(GoalEntity sg) {
        GoalStatus s = sg.getStatus();
        if (s == GoalStatus.SUBSUMED) return ClosureCheck.pass("subsumed");
        if (s == GoalStatus.ACTIVE) return ClosureCheck.block("still ACTIVE");

        Object raw = sg.getMetadata() != null ? sg.getMetadata().get("acceptanceCriteria") : null;
        if (!(raw instanceof List<?> l) || l.isEmpty()) {
            // A COMPLETED goal with no declared criteria was accepted by the evaluation that
            // promoted it — its description was the requirement and the completion is the
            // observation. Blocking it starves root closure on bookkeeping (observed 2026-06-11
            // 23:57: 2 of the 4 final blockers were COMPLETED goals whose only fault was
            // declaring no criteria). GIVEN_UP without criteria stays a blocker: abandoned
            // work with no observation of coverage.
            if (s == GoalStatus.COMPLETED) {
                return ClosureCheck.pass("completed; description was the requirement");
            }
            return ClosureCheck.block("no acceptanceCriteria declared");
        }

        Map<Integer, Boolean> passStatus = planner.getCriteriaPassStatus(sg);
        List<Integer> unmet = new ArrayList<>();
        int authoredUnmet = 0;
        for (int i = 1; i <= l.size(); i++) {
            Boolean passing = passStatus.get(i);
            if (passing == null || !passing) {
                // Spec-grounding (run 19): an unmet AUTHORED criterion cannot block root
                // closure — it is a requirement the loop invented (compile-diagnostic
                // fossil, unrequested test, minted type constraint), not something the
                // specification asks for. Runs 17/18/19 each died at this exact edge on
                // authored requirements while the spec-level behaviour worked.
                if (planner.isAuthoredCriterion(sg, i)) {
                    authoredUnmet++;
                } else {
                    unmet.add(i);
                }
            }
        }
        if (unmet.isEmpty()) {
            if (authoredUnmet > 0) {
                return ClosureCheck.pass("spec-bound criteria banked (" + authoredUnmet
                        + " unmet AUTHORED criterion(s) advisory, not blocking)");
            }
            return ClosureCheck.pass(s == GoalStatus.COMPLETED ? "all criteria banked" : "criteria banked despite " + s);
        }
        return ClosureCheck.block(s + " with unmet criteria " + unmet);
    }

    /**
     * T6-U: false -- and the run asked to halt -- when every other gate has let the root close and only a line no kept
     * test answers is left. Checked at the point of completion, not first: field112's receiver-questions runs were
     * refused 31 to 77 times each while the loop worked on, a refusal nothing in the run can lift (the tests are
     * frozen); one of them had reached 16/16. Asked here, the refusal comes once, when the work is otherwise done.
     */
    boolean completeRootUnlessUnanswerable(GoalEntity root) {
        List<com.walpro.autobuilder.goal.IntentCheck.Missing> missing = planner.inputTypesUnused();
        if (!missing.isEmpty()) {
            // T1-GV: the refusal says what is missing; the work item's criteria say what would answer it.
            List<String> unused = missing.stream().map(com.walpro.autobuilder.goal.IntentCheck.Missing::criterion).toList();
            String reason = "the project's own code does not use what an input's intent says to use: "
                    + String.join("; ", missing.stream().map(com.walpro.autobuilder.goal.IntentCheck.Missing::missing).toList());
            log.warn("T4-EC: root closure REFUSED -- {}", reason);
            planner.recordClosureRefusal("T4-EC", root.getId(), reason, unused);
            CoverageReviewResult injected = planner.workItems().injectCoverageGaps(root, List.of("[BUILD_FIX] Use what the input brought, in place"
                    + " of the project's own version of it -- " + String.join("; ", unused)), true);
            if (injected.injected().isEmpty()) planner.unanswerableAtClosure = reason;
            for (String id : injected.injectedIds()) {
                // Marker first, criteria second: see the T4-BP-3 work item.
                planner.setGoalMetadataString(id, com.walpro.autobuilder.run.build.BlockerTypes.ORIGINATING_GATE_KEY,
                        com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);
                planner.setGoalMetadataString(id, com.walpro.autobuilder.goal.IntentCheck.WORK_ITEM_KEY, "true");
                planner.setAcceptanceCriteria(id, unused);
            }
            return false;
        }
        Optional<List<String>> open = planner.derivedRequirementsNoTestAnswers(root);
        if (open.isPresent()) {
            // T1-GG: the project's code is one more implementation of the wording; a dropped test passing on it is kept.
            planner.derivedTests.acceptOnProjectCode();
            open = planner.derivedRequirementsNoTestAnswers(root);
        }
        if (open.isEmpty()) return true;
        String reason = "no test written from the requirement's wording could be kept for " + open.get().size()
                + " requirement(s), and a reading of the code does not confirm one: " + String.join("; ", open.get());
        log.warn("T6-U: root closure REFUSED -- {}", reason);
        planner.recordClosureRefusal("T6-U", root.getId(), reason, open.get());
        // T1-GG: the code can still change to pass the dropped tests, so the refusal is work first; the run halts once
        // that work has had its go -- completed or given up -- and the same requirements are still open.
        String item = DERIVED_WORK_ITEM + String.join("; ", open.get());
        GoalEntity twin = planner.workItems().findExactSubgoalTwin(item);
        if (twin == null || twin.getStatus() == GoalStatus.ACTIVE) {
            if (!planner.workItems().injectCoverageGaps(root, List.of(item)).injected().isEmpty()) return false;
        }
        planner.unanswerableAtClosure = reason;
        return false;
    }

    /** T1-GG: the work a refusal for requirements no kept test answers raises, before the run halts on it. */
    static final String DERIVED_WORK_ITEM = "[BUILD_FIX] Make the code do what these requirements say -- no test written"
            + " from their wording passes on it yet: ";

}
