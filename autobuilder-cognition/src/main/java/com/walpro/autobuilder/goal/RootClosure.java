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
        var evaluator = evaluator();
        if (evaluator.testsBeingWritten().isPresent()) return;
        var readings = readings();
        var ledger = evaluator.ledger(allSubgoals, readings);
        if (!ledger.blockers().isEmpty()) {
            decides(root, Optional.of(evaluator.recovery(allSubgoals, ledger, readings,
                    () -> planner.reopenWhenSuiteMoved && planner.suiteMeasure != null ? planner.suiteMeasure.ofTree() : null)));
            return;
        }
        // The gates run in this order, and the first one that refuses ends the attempt.
        var on = new ClosureEvaluator.Attempt(root.getId(), planner.specification(), cycleId(),
                planner::specBoundBehaviouralCriteria, planner::outputNow, planner::requirements,
                () -> planner.fileService.getRootDir().resolve("output"));
        if (refusesCoverage(root, evaluator.coverage(on)) || refuses(root, evaluator.packaging(on)) || refuses(root, evaluator.boot(on))
                || evaluator.runnablePackaging(on).isPresent() || refuses(root, evaluator.startupWiring(on))
                || refuses(root, evaluator.tests(on))) return;
        if (decides(root, evaluator.criteria(on, ledger.passingCriteria()))) return;
        completeRoot(root, ledger);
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
            case ClosureVerdict.Reopen reopen -> reopens(reopen);
            case ClosureVerdict.GiveUp giveUp -> givesUp(root, giveUp);
        };
    }

    /** What the ledger reads of a subgoal through the planner (T4-MD step 5 gives these their owners). */
    private ClosureEvaluator.SubgoalReadings readings() {
        String specification = planner.specification();
        boolean traceable = planner.specTraceability != null && specification != null
                && planner.specTraceability.hasTraceabilitySignal(specification);
        return new ClosureEvaluator.SubgoalReadings(planner::getCriteriaPassStatus, CriteriaBinding::isAuthored,
                g -> GoalEntityMapping.relationshipType(g)
                        == com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType.OPTIONAL_SUBGOAL
                        && planner.isExtraForClosure(g),
                g -> !traceable || planner.specTraceability.classify(specification, g) == SpecTraceability.Binding.REQUIRED);
    }

    /** Reopens blockers that can still be worked, each once; the convergence brake counts each first reopen. */
    private boolean reopens(ClosureVerdict.Reopen reopen) {
        for (var reopening : reopen.reopenings()) {
            GoalEntity sg = planner.goalMap.get(reopening.goalId());
            planner.recordGoalDisposition(sg, GoalDisposition.REOPENED, List.of(), reopening.reason());
            if (reopen.suiteMoved()) {
                sg.getMetadata().put(GoalPlannerService.SUITE_MOVED_REOPENS, 1);
                sg.getMetadata().put("cumulativeStagnatingCycles", 0);
            } else {
                sg.getMetadata().put("closureEdgeReopens", 1);
            }
            planner.workItems().countClosureEdgeReopen();
            log.warn("T2-DR: {}{}", reopening.detail(), reopen.suiteMoved() ? "" : " — reopened for rework");
            try {
                planner.goalGraphService.save(sg);
            } catch (Exception e) {
                log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", sg.getId(), e.getMessage());
            }
        }
        planner.persist();
        if (reopen.suiteMoved()) {
            log.warn("T2-DR: {} given-up blocker(s) reopened -- the operator's suite has improved since they were "
                    + "given up -- instead of giving up the root", reopen.reopenings().size());
        } else {
            if (planner.currentCycleContext != null) {
                planner.currentCycleContext = planner.currentCycleContext.issueRequest(
                        com.walpro.autobuilder.run.ChannelRequest.of(
                                BasicSignals.REPLAN_REQUESTED, 1.0, "closed-but-unmet-reopen",
                                com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
            }
            log.warn("T2-DR: {} closed-but-unmet blocker(s) reopened for rework instead of giving up the root",
                    reopen.reopenings().size());
        }
        return true;
    }

    /** No blocker can be reopened: the root is given up, and the run told its goal is exhausted. */
    private boolean givesUp(GoalEntity root, ClosureVerdict.GiveUp giveUp) {
        planner.markGoalGivenUp(root.getId(), "root goal exhausted: " + giveUp.reason());
        log.warn("T2-DR: root '{}' marked GIVEN_UP — {}; blockers={}", root.getId(), giveUp.reason(), giveUp.blockers());
        if (planner.currentCycleContext != null) {
            planner.currentCycleContext = planner.currentCycleContext.withGoalExhaustedReason("root-given-up");
        }
        return true;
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
    private void completeRoot(GoalEntity root, ClosureEvaluator.Ledger ledger) {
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
