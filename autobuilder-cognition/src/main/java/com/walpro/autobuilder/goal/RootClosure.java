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
 * Root closure: attempts to close the root when it is due (no subgoal ACTIVE, something judged has changed since the
 * last attempt) and applies what {@link ClosureEvaluator} decides. The subgoals' closure checks form a ledger; required
 * blockers are recovered (reopened, or the root is given up); otherwise the gates run in order (coverage, packaging,
 * boot, the runnable-packaging repair, startup wiring, tests, criteria) and the first one that refuses ends the
 * attempt. It reads the goal tree and writes through the goal commands.
 */
final class RootClosure {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RootClosure.class);

    private final GoalProgression progression;
    private final GoalTree tree;
    private final GoalCommands commands;

    RootClosure(GoalProgression progression) {
        this.progression = progression;
        this.tree = progression.tree;
        this.commands = progression.commands;
    }


    /** T4-CQ: what the last attempt that left the root ACTIVE judged; derived, not restored. */
    private String lastIncompleteInputs;
    private boolean repeatReported;

    /**
     * Attempts closure when it is due: the root has subgoals, none of them is ACTIVE, and something the attempt judges
     * has changed since the last attempt that left the root open.
     */
    void attemptIfDue(GoalEntity root, List<GoalEntity> allSubgoals) {
        if (allSubgoals.isEmpty() || allSubgoals.stream().anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE)) return;
        // T4-CQ: an attempt whose inputs have not changed cannot reach a different verdict. The gates package, boot
        // and test the artifact and may ask a model; the first adopted project's sixth run re-ran all of them about
        // twelve times per cycle against an unchanged tree (146 boot-gate runs), each time dropping the same blocked
        // repair as a paraphrase. Asking a model again on identical inputs is not new evidence either. The
        // fingerprint is the tree the gates judge plus every goal's state, so a merge, a retirement or an edited
        // criterion re-opens the question at once.
        if (inputsFingerprint().equals(lastIncompleteInputs)) {
            if (!repeatReported) {
                repeatReported = true;
                log.info("T4-CQ: closure not re-attempted — nothing it judges has changed since the "
                        + "last attempt, which did not complete the root");
            }
            return;
        }
        repeatReported = false;
        try {
            attempt(root, allSubgoals);
        } finally {
            // Recorded AFTER the attempt: an attempt that itself changes state (reopening a blocker, injecting a
            // repair) must not leave the pre-attempt state marked as judged.
            GoalEntity after = tree.rootGoalEntity();
            lastIncompleteInputs = after != null && after.getStatus() == GoalStatus.ACTIVE ? inputsFingerprint() : null;
        }
    }

    /** The tree the closure gates judge, plus every goal's state and criteria. */
    private String inputsFingerprint() {
        StringBuilder sb = new StringBuilder();
        // T4-EC slice 5: what was decided about the inputs is judged too: a conflict decided for the receiving project
        // changes neither the tree nor a goal, and without this the root would never be asked again.
        sb.append(commands.purpose().ledger().hashCode()).append('|');
        Map<String, String> output = progression.requirements.outputNow();
        if (output != null) {
            new TreeMap<>(output).forEach((path, content) ->
                    sb.append(path).append('=').append(content == null ? 0 : content.hashCode()).append(';'));
        }
        sb.append('|');
        tree.allGoalEntities().stream().sorted(Comparator.comparing(GoalEntity::getId)).forEach(g -> {
            sb.append(g.getId()).append(':').append(g.getStatus());
            // All of it: origin, criteria, planning, banks, reopen counts -- any of them can change a verdict.
            sb.append(':').append(new TreeMap<>(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g)));
            sb.append(';');
        });
        // T6-T: whether the project's own tests meet the objective decides closure too (criteria refused persistently,
        // criteria outside the tree) -- and it can change with the tree unchanged, when the gate's run lands later.
        sb.append("|objective=").append(progression.objectiveMetClosure != null && progression.objectiveMetClosure.objectiveMet());
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            return sb.toString(); // every JVM ships SHA-256; the raw text is a correct fallback
        }
    }

    private void attempt(GoalEntity root, List<GoalEntity> allSubgoals) {
        var evaluator = evaluator();
        if (evaluator.testsBeingWritten().isPresent()) return;
        var readings = readings();
        var ledger = evaluator.ledger(allSubgoals, readings);
        if (!ledger.blockers().isEmpty()) {
            decides(root, Optional.of(evaluator.recovery(allSubgoals, ledger, readings,
                    () -> progression.reopenWhenSuiteMoved && progression.suiteMeasure != null ? progression.suiteMeasure.ofTree() : null)));
            return;
        }
        // The gates run in this order, and the first one that refuses ends the attempt.
        var on = attemptOn(root);
        if (refusesCoverage(root, evaluator.coverage(on)) || refuses(root, evaluator.packaging(on)) || refuses(root, evaluator.boot(on))
                || evaluator.runnablePackaging(on).isPresent() || refuses(root, evaluator.startupWiring(on))
                || refuses(root, evaluator.tests(on))) return;
        if (decides(root, evaluator.criteria(on, ledger.passingCriteria()))) return;
        completeRoot(root, ledger);
    }

    /** Whether an active subgoal is done by evidence (the evaluator's judgment, read from the criteria ledger). */
    Optional<ClosureEvaluator.DoneBy> doneByEvidence(GoalEntity sg, com.walpro.autobuilder.run.CycleContextData context) {
        return evaluator().doneByEvidence(sg, readings(), context);
    }

    /** The checks moved to the evaluator so far, over the planner's gates (T4-MD step 3). */
    private ClosureEvaluator evaluator() {
        return new ClosureEvaluator(new ClosureEvaluator.Checks(progression.endpointSurfaceQuery, progression.packageGate,
                progression.bootGate, progression.testRunGate, progression.brokenTestQuarantine,
                new ClosureEvaluator.Criteria(progression.criteriaVerificationService, progression.closureClaimVerifier,
                        progression.exercisableCriterionQuery, progression.valueObservationProbe, progression.protectedPaths,
                        commands.derivedTests, progression.objectiveMetClosure)));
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

    /** What the ledger reads of a subgoal. */
    private ClosureEvaluator.SubgoalReadings readings() {
        String specification = commands.purpose().specification();
        boolean traceable = commands.specTraceability != null && specification != null
                && commands.specTraceability.hasTraceabilitySignal(specification);
        return new ClosureEvaluator.SubgoalReadings(tree::getCriteriaPassStatus, CriteriaBinding::isAuthored,
                GoalTree::isExtraOrigin,
                g -> !traceable || commands.specTraceability.classify(specification, g) == SpecTraceability.Binding.REQUIRED);
    }

    /** Reopens blockers that can still be worked, each once; the convergence brake counts each first reopen. */
    private boolean reopens(ClosureVerdict.Reopen reopen) {
        for (var reopening : reopen.reopenings()) {
            GoalEntity sg = tree.goals.get(reopening.goalId());
            commands.recordGoalDisposition(sg, GoalDisposition.REOPENED, List.of(), reopening.reason());
            if (reopen.suiteMoved()) {
                sg.getMetadata().put(GoalWorkingState.SUITE_MOVED_REOPENS, 1);
                sg.getMetadata().put(GoalWorkingState.STAGNATING_CYCLES, 0);
            } else {
                sg.getMetadata().put(GoalWorkingState.CLOSURE_EDGE_REOPENS, 1);
            }
            progression.workItems.countClosureEdgeReopen();
            log.warn("T2-DR: {}{}", reopening.detail(), reopen.suiteMoved() ? "" : " — reopened for rework");
            try {
                progression.goalGraphService.save(sg);
            } catch (Exception e) {
                log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", sg.getId(), e.getMessage());
            }
        }
        commands.persist();
        if (reopen.suiteMoved()) {
            log.warn("T2-DR: {} given-up blocker(s) reopened -- the operator's suite has improved since they were "
                    + "given up -- instead of giving up the root", reopen.reopenings().size());
        } else {
            if (tree.cycleContext != null) {
                tree.cycleContext = tree.cycleContext.issueRequest(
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
        progression.markGoalGivenUp(root.getId(), "root goal exhausted: " + giveUp.reason());
        log.warn("T2-DR: root '{}' marked GIVEN_UP — {}; blockers={}", root.getId(), giveUp.reason(), giveUp.blockers());
        if (tree.cycleContext != null) {
            tree.cycleContext = tree.cycleContext.withGoalExhaustedReason("root-given-up");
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
        CoverageReviewResult injected = progression.workItems.injectCoverageGaps(root, gaps.workItems());
        if (injected.injected().isEmpty()) {
            progression.refusals.refuseClosureUnrepairable("T2-EI D2", gaps.workItems().size() + " missing endpoint(s)");
            return true;
        }
        for (String id : injected.injectedIds()) {
            GoalEntity workItem = tree.goals.get(id);
            if (workItem == null) continue;
            List<String> criteria = gaps.criteriaFor().apply(workItem.getDescription());
            if (!criteria.isEmpty()) commands.setAcceptanceCriteria(id, criteria);
        }
        if (gaps.entryPointMissing()) {
            log.warn("T4-CV: root closure blocked — the specification names endpoints but no"
                    + " application source declares an entry point; injected as a work item");
            progression.refusals.recordClosureRefusal("T4-CV", root.getId(),
                    "the specification names endpoints but no application source declares an entry point", List.of());
        }
        log.warn("T2-EI D2: root closure blocked — {} coverage gap(s) injected as work items: {}",
                injected.injected().size(), injected.injected());
        progression.refusals.recordClosureRefusal("T2-EI", root.getId(),
                injected.injected().size() + " endpoint coverage gap(s)", List.of());
        return true;
    }

    private String cycleId() {
        return tree.cycleContext != null ? tree.cycleContext.cycleName() : "completion-edge";
    }

    /** Applies an evaluator's refusal, if there is one: its repair becomes a work item. True when it refused. */
    private boolean refuses(GoalEntity root, Optional<ClosureVerdict.Refusal> verdict) {
        if (verdict.isEmpty()) return false;
        var refusal = verdict.get();
        var repair = refusal.repair();
        if (repair == null) {
            // No work answers it: the check repaired the project's files itself, or nothing in the run can.
            progression.refusals.recordClosureRefusal(refusal.gate(), root.getId(), refusal.failure(), refusal.refutedCriteria());
            if (refusal.recording() != ClosureVerdict.Recording.RECORDED) tree.unanswerableAtClosure = refusal.failure();
            return true;
        }
        java.util.function.Consumer<String> prepare = id -> {
            // The work item first, the criteria second: their binding asks whether the item is the criteria gate's,
            // and asked before the stamp it read "gate-owned build health" and stamped the specification's own words
            // AUTHORED (run 2026-09-09_23-39-58).
            if (repair.originatingGate() != null || repair.claim() != null || repair.intentCheck()) {
                commands.updateWorkItem(id, item -> item
                        .withOriginatingGate(repair.originatingGate() != null ? repair.originatingGate() : item.originatingGate())
                        .withClaim(repair.claim() != null ? repair.claim() : item.claim())
                        .withIntentCheck(repair.intentCheck() || item.intentCheck()));
            }
            if (!repair.criteria().isEmpty()) commands.setAcceptanceCriteria(id, repair.criteria());
        };
        if (refusal.recording() == ClosureVerdict.Recording.NOT_RECORDED) {
            progression.workItems.injectCoverageGaps(root, List.of(repair.description()), repair.gateObservation())
                    .injectedIds().forEach(prepare);
            return true;
        }
        if (refusal.recording() == ClosureVerdict.Recording.UNANSWERABLE_UNLESS_RAISED) {
            progression.refusals.recordClosureRefusal(refusal.gate(), root.getId(), refusal.failure(), refusal.refutedCriteria());
            CoverageReviewResult raised = progression.workItems.injectCoverageGaps(root, List.of(repair.description()),
                    repair.gateObservation());
            if (raised.injected().isEmpty()) tree.unanswerableAtClosure = refusal.failure();
            raised.injectedIds().forEach(prepare);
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
        CoverageReviewResult injected = progression.workItems.injectCoverageGaps(root, List.of(workItem), gateObservation);
        if (injected.injected().isEmpty()) {
            progression.refusals.refuseClosureUnrepairable(gate, failure);
            return true;
        }
        injected.injectedIds().forEach(prepare);
        log.warn("{}: root closure blocked — {}; work item injected", gate, failure);
        progression.refusals.recordClosureRefusal(gate, root.getId(), failure, refutedCriteria);
        return true;
    }

    /** Every gate passed: the root completes, unless what is left cannot be answered in this tree (T6-T). */
    private void completeRoot(GoalEntity root, ClosureEvaluator.Ledger ledger) {
        String rationale = "closure ledger clear: " + ledger.passing() + " subgoal(s) accounted for"
                + (ledger.subsumed() > 0 ? " (" + ledger.subsumed() + " subsumed)" : "");
        // T6-T: criteria let go earlier are banked as met once their work item is fulfilled, so the ledger
        // reads clear; the reason still names them (rung1 run 2026-10-19_19-40-28 said "ledger clear").
        if (progression.objectiveMetClosure != null && !progression.objectiveMetClosure.stalledCriteria().isEmpty()) {
            rationale += "; let go earlier with the objective met by the project's own tests, open: "
                    + String.join("; ", progression.objectiveMetClosure.stalledCriteria());
        }
        completes(root, new ClosureVerdict.Completion(rationale));
    }

    /** The attempt on {@code root}: what the evaluator reads, read when a check asks. */
    private ClosureEvaluator.Attempt attemptOn(GoalEntity root) {
        return new ClosureEvaluator.Attempt(root.getId(), commands.purpose().specification(), cycleId(),
                progression.requirements::specBoundBehaviouralCriteria, progression.requirements::outputNow, () -> commands.purpose().requirements(),
                () -> progression.fileService.getRootDir().resolve("output"), progression.requirements::inputTypesUnused,
                description -> progression.workItems.findExactSubgoalTwin(description));
    }

    /**
     * Completes the root for the verdict's reason -- unless, checked at the point of completion, what an input says to
     * use is unused (T4-EC) or a requirement no kept test answers is left (T6-U).
     */
    private boolean completes(GoalEntity root, ClosureVerdict.Completion completion) {
        var evaluator = evaluator();
        var on = attemptOn(root);
        if (refuses(root, evaluator.intentCheck(on)) || refuses(root, evaluator.derivedRequirements(on))) return true;
        if (progression.markGoalCompleted(root.getId(), "root goal satisfied: " + completion.reason())
                instanceof MarkCompletedResult.Completed) {
            log.info("T2-DR: root '{}' marked COMPLETED — {}", root.getId(), completion.reason());
        }
        return true;
    }


}
