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
        var evaluator = evaluator();
        var on = new ClosureEvaluator.Attempt(root.getId(), planner.specification(), cycleId(),
                planner::specBoundBehaviouralCriteria, planner::outputNow, planner::requirements,
                () -> planner.fileService.getRootDir().resolve("output"));
        if (refusesCoverage(root, evaluator.coverage(on)) || refuses(root, evaluator.packaging(on)) || refuses(root, evaluator.boot(on))
                || evaluator.runnablePackaging(on).isPresent() || refuses(root, evaluator.startupWiring(on))
                || refuses(root, evaluator.tests(on))) return;
        if (decides(root, evaluator.criteria(on, ledger.passingCriteria()))) return;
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
            if (check.passes()) {
                passing++;
                if (sg.getStatus() == GoalStatus.SUBSUMED) subsumed++;
                // BUILD_FIX goals' done-ness is owned by the deterministic gates: T1-DR closes
                // them when the build goes green, and the package/test gates re-prove build
                // health at this same edge every closure attempt. Their criteria are build-status
                // facts ("mvn compile exits 0") the LLM verifier cannot read from source — feeding
                // them to T4-BP-3 adds only false-block risk, never information.
                boolean gateOwned = com.walpro.autobuilder.run.build.BlockerTypes.isBuildFix(sg)
                        // ...except the completion edge's own criteria item, whose criteria are
                        // the requirements this verification exists to check. Skipping them let a
                        // subsumed criteria item take the unmet requirement out of the set.
                        && !com.walpro.autobuilder.run.build.BlockerTypes.isFromCriteriaGate(sg);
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
                Object raw = sg.getAcceptanceCriteria();
                if (raw instanceof List<?> l) {
                    for (int ci = 0; ci < l.size(); ci++) {
                        Object c = l.get(ci);
                        // Spec-grounding (run 19): AUTHORED criteria never join the completion-
                        // verification set — re-verifying an invented requirement at the root
                        // edge is exactly how a false ✗ on it walls the whole run.
                        if (c != null && !planner.isAuthoredCriterion(sg, ci + 1)) passingCriteria.add(c.toString());
                    }
                }
            } else if (GoalEntityMapping.relationshipType(sg)
                    == com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.OPTIONAL_SUBGOAL
                    && planner.isExtraForClosure(sg)) {
                // T4-MN: absorbed only when the journal holds the subgoal as optional (extra origin, decided when it was
                // made) AND the planner does not need it -- spec traceability may make the planner stricter (a subgoal
                // naming a spec endpoint is required whatever its origin), never looser than the kernel.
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

    /** The checks moved to the evaluator so far, over the planner's gates (T4-MD step 3). */
    private ClosureEvaluator evaluator() {
        return new ClosureEvaluator(new ClosureEvaluator.Checks(planner.endpointSurfaceQuery, planner.packageGate,
                planner.bootGate, planner.testRunGate, planner.brokenTestQuarantine,
                new ClosureEvaluator.Criteria(planner.criteriaVerificationService, planner.closureClaimVerifier,
                        planner.exercisableCriterionQuery, planner.valueObservationProbe, planner.protectedPaths,
                        planner.derivedTests, planner.objectiveMetClosure)));
    }

    /** Applies whatever the evaluator decided, if it decided anything. True when the attempt ends here. */
    private boolean decides(GoalEntity root, Optional<ClosureVerdict> verdict) {
        if (verdict.isEmpty()) return false;
        return switch (verdict.get()) {
            case ClosureVerdict.Refusal refusal -> refuses(root, Optional.of(refusal));
            case ClosureVerdict.CoverageGaps gaps -> refusesCoverage(root, Optional.of(gaps));
            case ClosureVerdict.Deferral deferral -> true;
            case ClosureVerdict.Completion completion -> completes(root, completion);
        };
    }

    /**
     * Applies a coverage refusal, if there is one: the gaps become work items, each with the criteria its wording
     * calls for; the missing entry point is recorded first. When none can be raised, because each repeats given-up
     * work, the refusal is unrepairable (T4-DK). True when it refused.
     */
    private boolean refusesCoverage(GoalEntity root, Optional<ClosureVerdict.CoverageGaps> verdict) {
        if (verdict.isEmpty()) return false;
        var gaps = verdict.get();
        CoverageReviewResult injected = planner.workItems().injectCoverageGaps(root, gaps.workItems());
        if (injected.injected().isEmpty()) {
            planner.refuseClosureUnrepairable("T2-EI D2", gaps.workItems().size() + " missing endpoint(s)");
            return true;
        }
        for (String id : injected.injectedIds()) {
            GoalEntity workItem = planner.goalMap.get(id);
            if (workItem == null) continue;
            List<String> criteria = gaps.criteriaFor().apply(workItem.getDescription());
            if (!criteria.isEmpty()) planner.setAcceptanceCriteria(id, criteria);
        }
        if (gaps.entryPointMissing()) {
            log.warn("T4-CV: root closure blocked — the specification names endpoints but no"
                    + " application source declares an entry point; injected as a work item");
            planner.recordClosureRefusal("T4-CV", root.getId(),
                    "the specification names endpoints but no application source declares an entry point", List.of());
        }
        log.warn("T2-EI D2: root closure blocked — {} coverage gap(s) injected as work items: {}",
                injected.injected().size(), injected.injected());
        planner.recordClosureRefusal("T2-EI", root.getId(),
                injected.injected().size() + " endpoint coverage gap(s)", List.of());
        return true;
    }

    private String cycleId() {
        return planner.currentCycleContext != null ? planner.currentCycleContext.cycleName() : "completion-edge";
    }

    /** Applies an evaluator's refusal, if there is one: its repair becomes a work item. True when it refused. */
    private boolean refuses(GoalEntity root, Optional<ClosureVerdict.Refusal> verdict) {
        if (verdict.isEmpty()) return false;
        var refusal = verdict.get();
        var repair = refusal.repair();
        if (repair == null) {
            // No work answers it: the check repaired the project's files itself, or nothing in the run can.
            planner.recordClosureRefusal(refusal.gate(), root.getId(), refusal.failure(), refusal.refutedCriteria());
            if (refusal.recording() == ClosureVerdict.Recording.UNANSWERABLE) planner.unanswerableAtClosure = refusal.failure();
            return true;
        }
        java.util.function.Consumer<String> prepare = id -> {
            // The work item first, the criteria second: their binding asks whether the item is the criteria gate's,
            // and asked before the stamp it read "gate-owned build health" and stamped the specification's own words
            // AUTHORED (run 2026-09-09_23-39-58).
            if (repair.originatingGate() != null || repair.claim() != null) {
                planner.updateWorkItem(id, item -> item
                        .withOriginatingGate(repair.originatingGate() != null ? repair.originatingGate() : item.originatingGate())
                        .withClaim(repair.claim() != null ? repair.claim() : item.claim()));
            }
            if (!repair.criteria().isEmpty()) planner.setAcceptanceCriteria(id, repair.criteria());
        };
        if (refusal.recording() == ClosureVerdict.Recording.NOT_RECORDED) {
            planner.workItems().injectCoverageGaps(root, List.of(repair.description()), repair.gateObservation())
                    .injectedIds().forEach(prepare);
            return true;
        }
        return refuseWithRepair(root, refusal.gate(), refusal.failure(), repair.description(), repair.gateObservation(),
                prepare, refusal.refutedCriteria());
    }

    /**
     * A gate refused closure: its repair becomes a work item, prepared by {@code prepare}, and the refusal is recorded
     * with the criteria it names. When no work item can be injected, because the same repair was already given up,
     * the refusal is unrepairable (T4-DK). Either way the attempt ends here, so this returns true.
     *
     * <p>T4-DK: a closure gate detected a real failure and could not inject its repair, because the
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
        completes(root, new ClosureVerdict.Completion(rationale));
    }

    /** Completes the root for the verdict's reason, unless what is left cannot be answered in this tree. */
    private boolean completes(GoalEntity root, ClosureVerdict.Completion completion) {
        if (!completeRootUnlessUnanswerable(root)) return true;
        if (planner.markGoalCompleted(root.getId(), "root goal satisfied: " + completion.reason())
                instanceof MarkCompletedResult.Completed) {
            log.info("T2-DR: root '{}' marked COMPLETED — {}", root.getId(), completion.reason());
        }
        return true;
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
     * completion is unproven and the work goes back to the ladder. Unlike the T1-FG twin reopen
     * (which clears the whole pass-map because the re-detected gap contradicts the completion
     * wholesale), the bank here IS the diagnosis: verification marked specific criteria unmet
     * against current code. Keeping it blocks the "all criteria banked" early exit (the run-9
     * oscillation cannot start) and keeps retry budget and division focused on the unmet work.
     * Bounded to one reopen per goal via the shared {@code closureEdgeReopens} counter.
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
        // T4-MN: a given-up subgoal is FAILED in the journal, and the kernel fulfils no root over a failed required
        // subgoal -- banked criteria, or unmet ones the planner wrote itself, do not change that. Only an optional
        // subgoal (extra origin) is let go, by the ledger's absorption.
        if (s == GoalStatus.GIVEN_UP) return ClosureCheck.block("given up");

        Object raw = sg.getAcceptanceCriteria();
        if (!(raw instanceof List<?> l) || l.isEmpty()) {
            // A COMPLETED goal with no declared criteria was accepted by the evaluation that
            // promoted it — its description was the requirement and the completion is the
            // observation. Blocking it starves root closure on bookkeeping (observed 2026-06-11
            // 23:57: 2 of the 4 final blockers were COMPLETED goals whose only fault was
            // declaring no criteria).
            return ClosureCheck.pass("completed; description was the requirement");
        }

        Map<Integer, Boolean> passStatus = planner.getCriteriaPassStatus(sg);
        List<Integer> unmet = new ArrayList<>();
        int authoredUnmet = 0;
        for (int i = 1; i <= l.size(); i++) {
            Boolean passing = passStatus.get(i);
            if (passing == null || !passing) {
                // Spec-grounding (run 19): an unmet AUTHORED criterion does not reopen a completed
                // goal — it is a requirement the loop invented (compile-diagnostic fossil,
                // unrequested test, minted type constraint), not something the specification
                // asks for. (T4-MN: a GIVEN_UP goal is not saved by it -- see above.)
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
            return ClosureCheck.pass("all criteria banked");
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
                planner.updateWorkItem(id, item -> item.withOriginatingGate(com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA));
                planner.updateWorkItem(id, item -> item.withIntentCheck(true));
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
