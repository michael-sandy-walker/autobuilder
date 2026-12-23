package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalKind;
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalView;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * T4-MD step 8: how a goal's progress moves the tree. Applying a cycle's verdict to its goal, promoting past a
 * finished subgoal, settling the pointer when nothing is current, and the root's closure that follows (verify before a
 * pause, fulfilled instead of pruned, a stuck parent given up), and an exhausted goal restructured instead of given up
 * (graduated, its residue re-scoped, or divided per criterion). The judgment is {@link ClosureEvaluator}'s, the
 * pointer's moves {@link GoalSelection}'s and the writes {@link GoalCommands}'.
 */
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "a call's rationale while the call runs and whether a re-plan is under way; neither outlives the call or "
                + "the planning step, and the closure's last judged inputs are derived again")
public class GoalProgression {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalProgression.class);

    final WorkItemIntake workItems;
    final ClosureClaims closureClaims;
    final ClosureRefusals refusals;
    final RequirementsView requirements;
    final com.walpro.autobuilder.graph.goal.GoalGraphService goalGraphService;
    final com.walpro.autobuilder.platform.FileService fileService;
    final GoalTree tree;
    private final GoalSelection current;
    final GoalCommands commands;

    /** Whether the root goal can complete now; see {@link RootClosure}. */
    private final RootClosure rootClosure;

    /**
     * T2-FL: how many declined-leaf reasons one promotion sweep carries onto its behaviour event.
     * A sample, not a census -- the counts on the event are the measurement and they are exact;
     * these are there so a reader learns WHAT the sweep objected to without opening an archived
     * log, and a sweep facing thirty leaves would otherwise put thirty prose lines into every
     * cycle's trace.
     */
    private static final int PROMOTION_REASON_SAMPLE_CAP = 5;

    /** T3-BP: threaded from applyGoalProgress(3-arg) into promoteCurrentSubGoal → markGoalCompleted. */
    private String pendingFulfillmentResolution = null;

    /**
     * The goal a give-up with a caller's rationale is under way for, and that rationale (the goal's own resolution
     * when it has one). Keyed by goal: a cascade that gives up another goal inside the same call does not take it.
     */
    private String pendingGiveUpGoalId = null;
    private String pendingGiveUpResolution = null;

    /**
     * Replan atomicity (2026-06-09 design lens): true while the planner agent is executing its
     * prune-then-inject sequence. {@link #autoCompleteRootIfSatisfied()} defers while set, so a
     * transiently-empty active set mid-replan can never complete the root.
     */
    private volatile boolean planningInProgress = false;

    /** The planner's re-plan of a goal whose work ran out; registered by the planner agent. */
    @lombok.Setter
    private PlanningCallback planningCallback = (ctx, parentId) -> {
        // Default: log and ignore. Return -1 to signal "no planner registered" so that
        // autoCompleteRootIfSatisfied still runs (not the T1-BK dedup-blocked case).
        log.warn("No planning callback defined. Ignoring planInto({})", parentId);
        return -1;
    };

    public GoalProgression(GoalTree tree, GoalCommands commands, WorkItemIntake workItems, ClosureClaims closureClaims,
                           ClosureRefusals refusals, RequirementsView requirements,
                           com.walpro.autobuilder.graph.goal.GoalGraphService goalGraphService,
                           com.walpro.autobuilder.platform.FileService fileService) {
        this.tree = tree;
        this.current = tree.current;
        this.commands = commands;
        this.workItems = workItems;
        this.closureClaims = closureClaims;
        this.refusals = refusals;
        this.requirements = requirements;
        this.goalGraphService = goalGraphService;
        this.fileService = fileService;
        this.rootClosure = new RootClosure(this);
    }

    // ---- what the closure and the completion edge consult; each optional, absent in narrow tests ----

    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.structure.EndpointSurfaceQuery endpointSurfaceQuery;
    /** T6-T: the objective met by the project's own tests, with the criteria still open no longer moving. */
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    ObjectiveMetClosure objectiveMetClosure;
    /** T4-BP: code-aware feature verification. */
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService criteriaVerificationService;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    GoalSimilarityService goalSimilarityService;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.ExercisableCriterionQuery exercisableCriterionQuery;
    /** T6-T: the operator's suite on the merged tree, recorded at a give-up and read at the root give-up. */
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.OperatorSuiteMeasure suiteMeasure;
    /** T4-AJ: semantic equivalence reviewer for orphan adoption. */
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    GoalAdoptionService goalAdoptionService;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.PackageGate packageGate;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.BootGate bootGate;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.TestRunGate testRunGate;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.BrokenTestQuarantine brokenTestQuarantine;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.ClosureClaimVerifier closureClaimVerifier;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.ValueObservationProbe valueObservationProbe;
    @lombok.Setter @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.ProtectedPaths protectedPaths;
    /** Off: a given-up blocker is never reopened because the suite moved past it (as before option B'). */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Value("${autobuilder.goal.reopen-when-suite-moved:true}")
    boolean reopenWhenSuiteMoved = true;

    /** Convenience wrapper that also records a resolution rationale for GIVEN_UP or FULFILLED transitions. */
    public GoalProgressApplicationResult applyGoalProgress(String goalId, GoalProgressState progress, String rationale) {
        if (rationale != null && goalId != null) {
            GoalEntity g = tree.goals.get(goalId);
            if (g != null) {
                if (progress == GoalProgressState.GIVEN_UP) {
                    pendingGiveUpGoalId = goalId;
                    pendingGiveUpResolution = g.getResolution() != null ? g.getResolution() : rationale;
                } else if (progress == GoalProgressState.FULFILLED) {
                    pendingFulfillmentResolution = rationale;
                }
            }
        }
        try {
            return applyGoalProgress(goalId, progress);
        } finally {
            pendingFulfillmentResolution = null;
            pendingGiveUpGoalId = null;
            pendingGiveUpResolution = null;
        }
    }

    public GoalProgressApplicationResult applyGoalProgress(String goalId, GoalProgressState progress) {
        if (goalId == null || progress == null) {
            log.warn("applyGoalProgress called with null goalId or progress. goalId={}, progress={}", goalId, progress);
            return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
        }

        GoalEntity g = tree.goals.get(goalId);
        if (g == null) {
            log.warn("applyGoalProgress: unknown goalId={}, skipping.", goalId);
            return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
        }

        final String beforeCurrentSubGoalId = current.id();
        final GoalStatus rootBefore = (tree.rootId != null && tree.goals.get(tree.rootId) != null)
                ? tree.goals.get(tree.rootId).getStatus()
                : null;

        Map<String, Object> metadata = g.getMetadata();

        metadata.put("lastProgressState", progress.name());
        metadata.put("lastUpdated", Instant.now().toString());

        boolean promoted = false;

        switch (progress) {
            case FULFILLED -> {
                // T2-EI D2 promoting direction: an endpoint work item's done-ness is decidable
                // deterministically — the request mapping either exists in the output or it
                // does not. Score-based/banked promotion kept marking these FULFILLED while the
                // endpoint was absent (runs 7/9: the D2 gate then contradicted the completion at
                // the next closure visit — 262-reopen oscillation). Same abstain rules as the
                // closure-edge query: no output or ungroundable mappings = no opinion, proceed.
                if (endpointSurfaceQuery != null) {
                    // T2-EL: the criteria are subject to the same structural arbiter as the
                    // description — a criterion naming an endpoint the output provably does not
                    // serve cannot be banked MET, whichever route (criteria checker, blanket
                    // bank below) claimed it. Reconciling corrects the persisted bank, so the
                    // T3-BL early exit stops re-firing on the stale read (run-20 livelock:
                    // the D2 refusal below blocked every promotion but left the bank standing,
                    // and the early exit re-fired on it for 283 cycles — the reconcile must
                    // therefore run BEFORE the description-based refusal returns).
                    int contradicted = reconcileCriteriaAgainstStructure(goalId);
                    if (contradicted > 0) {
                        log.warn("T2-EL: refusing FULFILLED for goalId={} — {} criteria name endpoint(s) with no request mapping in the output",
                                goalId, contradicted);
                        return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
                    }
                    var demanded = endpointSurfaceQuery.endpointFromWorkItem(g.getDescription());
                    if (demanded.isPresent()) {
                        Map<String, String> output = requirements.outputNow();
                        var built = endpointSurfaceQuery.isBuilt(demanded.get(), output);
                        if (built.isPresent() && !built.get()) {
                            log.warn("T2-EI D2: refusing FULFILLED for endpoint work item [{}] — {} still has no request mapping in the output",
                                    goalId, demanded.get());
                            return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
                        }
                    }
                }
                // T6-T: a work item the CRITERIA gate raised (the closure's verifier could not confirm these criteria)
                // is discharged by that verifier, not by a score. Ladder-rows run 2026-10-06_16-35-49: such an item was
                // marked fulfilled by "score-based closure" and by the interpreter, every criterion banked met, and the
                // next closure refused the identical four criteria again -- a chain only the deadline ended. A
                // contradiction keeps the item open; no answer lets it through (the closure checks again).
                if (com.walpro.autobuilder.run.build.BlockerTypes.isFromCriteriaGate(g)
                        && criteriaVerificationService != null) {
                    List<String> criteria = GoalTree.acceptanceCriteriaOf(g);
                    Map<String, String> output = requirements.outputNow();
                    if (!criteria.isEmpty() && output != null && !output.isEmpty()) {
                        var check = criteriaVerificationService.verifyCompletion(closing(g), g.getDescription(), criteria, output);
                        if (check.answered() && check.unconfirmed().isPresent()) {
                            // T6-T: unless the same criteria keep being refused and the project's own tests show the
                            // objective met -- then the item goes, and the root closes with them named open.
                            boolean stalled = objectiveMetClosure != null
                                    && objectiveMetClosure.refused(check.unconfirmedCriteria())
                                    && objectiveMetClosure.objectiveMet();
                            // T6-T: refused again on a tree that has not changed -- no new evidence can come, so ask
                            // once more without the cache; a second reading that still does not confirm lets it go.
                            boolean confirmedOnSecondReading = false;
                            if (!stalled && objectiveMetClosure != null && objectiveMetClosure.objectiveMet()
                                    && objectiveMetClosure.refusedOnUnchangedTree(check.unconfirmedCriteria(), treeDigest(output))) {
                                var second = criteriaVerificationService.verifySecondOpinion(
                                        closing(g), g.getDescription(), check.unconfirmedCriteria(), output);
                                if (second.answered() && second.unconfirmed().isEmpty() && second.outsideTree().isEmpty()) {
                                    confirmedOnSecondReading = true;
                                    log.warn("T6-T: criteria-gate work item [{}] confirmed on a second reading -- refused"
                                            + " again on an unchanged tree, then asked afresh: {}", goalId,
                                            String.join("; ", check.unconfirmedCriteria()));
                                } else {
                                    objectiveMetClosure.stalledOnUnchangedTree(check.unconfirmedCriteria());
                                    stalled = true;
                                }
                            }
                            if (stalled) {
                                // T4-EC: a let-go is final. ALL of the item's criteria are stalled, not only the ones this
                                // reading refused -- ledger-import-dependency run 2026-10-21_14-42-26 let its item go on 23
                                // of 24, the root then refused all 24, allStalled did not hold, and the closure's coverage
                                // review reopened the very item it had let go (it is the gap's exact twin); the loop ground
                                // on it until stopped. The mark keeps the review from reopening it (injectCoverageGaps).
                                objectiveMetClosure.stalledOnUnchangedTree(GoalTree.acceptanceCriteriaOf(g));
                                commands.redefine(List.of(GoalCommands.Redefinition.of(g)
                                        .planning(planning -> planning.withLetGoWithObjectiveMet(true))));
                                log.warn("T6-T: criteria-gate work item [{}] stalled -- the objective is met by the project's own"
                                        + " tests and the same criteria are refused again and again: {}", goalId, check.unconfirmed().get());
                            }
                            // T4-MN: a stalled item is not fulfilled -- the journal closes a goal only on a confirming
                            // reading. It stays open (the retry ladder decides it); the mark keeps the coverage review
                            // from reopening it once given up, and the stall stays recorded for the root's closure.
                            if (!confirmedOnSecondReading) {
                                log.warn("T6-T: refusing FULFILLED for criteria-gate work item [{}] -- the verifier that raised it"
                                        + " still does not confirm: {}", goalId, check.unconfirmed().get());
                                commands.unbank(g, criteria, check.unconfirmedCriteria());
                                return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
                            }
                        }
                    }
                }
                // Bank every defined criterion as true before flipping status — FULFILLED
                // means "criteria are met", so the ledger must reflect that. Centralising the
                // bank here covers every FULFILLED entry point (transitionGoal, the T2-CC
                // #NoDiff close, the T3-BL early-exit, etc.) so no caller can drift apart.
                if (goalId.equals(current.id())) {
                    log.info("applyGoalProgress: FULFILLED for currentSubGoalId={} -> promoting branch.", goalId);

                    // promoteCurrentSubGoal() already marks current as completed and advances currentSubGoalId
                    boolean advanced = promoteCurrentSubGoal();
                    promoted = advanced;
                } else {
                    log.info("applyGoalProgress: FULFILLED for non-current goalId={} -> marking completed.", goalId);
                    MarkCompletedResult nonCurrentResult = markGoalCompleted(goalId,
                            pendingFulfillmentResolution);
                    // T1-ET Part B: the result carries the T1-DD refusal directly — no need to
                    // re-read goalMap state to infer what markGoalCompleted just did. The
                    // post-hoc {@code getStatus() == ACTIVE} check was both fragile (other
                    // mutators between the call and re-read could mask the refusal) and
                    // ambiguous (an ACTIVE status here had three possible causes).
                    switch (nonCurrentResult) {
                        case MarkCompletedResult.RefusedActiveDescendants refused ->
                                log.info("T1-DD: skipped — applyGoalProgress non-current FULFILLED for goalId={} kept ACTIVE due to {} active descendants (repointed to {}).",
                                        goalId, refused.activeChildCount(), refused.repointedCurrentSubGoalId());
                        case MarkCompletedResult.RefusedClaimRefuted refuted ->
                                log.warn("T4-CU: skipped — applyGoalProgress non-current FULFILLED for goalId={} kept ACTIVE; the running artifact contradicts its criteria: {}",
                                        goalId, refuted.contradiction());
                        case MarkCompletedResult.RefusedByKernel refused -> { /* retain the active goal */ }
                        case MarkCompletedResult.Completed completed -> { /* standard flow */ }
                        case MarkCompletedResult.UnknownGoal unknown -> { /* nothing happened */ }
                    }
                }
            }
            case GIVEN_UP -> {
                log.info("applyGoalProgress: GIVEN_UP for goalId={} -> marking given up.", goalId);
                markGoalGivenUp(goalId, goalId.equals(pendingGiveUpGoalId) ? pendingGiveUpResolution : g.getResolution());
                if (goalId.equals(current.id())) {
                    String next = current.moveOnFrom(goalId, tree.order());
                    if (next != null) commands.ensureAttemptIdsFor(next);
                    log.info("applyGoalProgress: GIVEN_UP advanced currentSubGoalId from {} to {}", goalId, next);
                    commands.persistPointersToGraph();
                }
            }
            default -> {
                // PROGRESSING / STAGNATING / REGRESSING / NOT_EVALUATED:
                // metadata only
                log.debug("applyGoalProgress: progress={} for goalId={} recorded as metadata only.", progress, goalId);
            }
        }

        final String afterCurrentSubGoalId = current.id();
        final GoalStatus rootAfter = (tree.rootId != null && tree.goals.get(tree.rootId) != null)
                ? tree.goals.get(tree.rootId).getStatus()
                : null;

        boolean rootAutoCompleted = (rootBefore == GoalStatus.ACTIVE && rootAfter == GoalStatus.COMPLETED);

        // Persist: don’t just save 'g' — promotion changes other nodes too.
        // Save the ones most likely affected.
        Set<String> idsToSave = new HashSet<>();
        idsToSave.add(goalId);
        if (beforeCurrentSubGoalId != null) idsToSave.add(beforeCurrentSubGoalId);
        if (afterCurrentSubGoalId != null) idsToSave.add(afterCurrentSubGoalId);
        if (tree.rootId != null) idsToSave.add(tree.rootId);

        for (String id : idsToSave) {
            GoalEntity e = tree.goals.get(id);
            if (e != null) {
                goalGraphService.save(e);
            }
        }

        commands.persist();

        // Important: “adopted” should mean “subgoal changed”
        boolean actuallyPromoted = promoted && (beforeCurrentSubGoalId == null || !beforeCurrentSubGoalId.equals(afterCurrentSubGoalId));

        return new GoalProgressApplicationResult(goalId, actuallyPromoted, beforeCurrentSubGoalId, afterCurrentSubGoalId, rootAutoCompleted);

    }

    /**
     * Single banking-aware terminal transition. Encodes both the target {@link GoalStatus} and
     * its paired ledger write (criteria banking) so call sites no longer pick the two
     * independently — replacing scattered direct use of {@link #markGoalCompleted} /
     * {@link #markGoalGivenUp} / raw {@link GoalEntity#setStatus(GoalStatus)} from non-cascade
     * sites.
     * <p>
     * Behaviour by target status:
     * <ul>
     *   <li>{@link GoalStatus#COMPLETED} — bank every defined criterion as {@code true} (no-op
     *       when none defined), then delegate to {@link #applyGoalProgress(String,
     *       GoalProgressState, String)} so cascade / promotion / sync logic is reused.</li>
     *   <li>{@link GoalStatus#GIVEN_UP} — delegate to {@code applyGoalProgress(GIVEN_UP)};
     *       leaves the ledger alone. The T2-DR auto-promotion may still flip GIVEN_UP →
     *       SUBSUMED when criteria were already banked by an earlier path.</li>
     *   <li>{@link GoalStatus#SUBSUMED} — set status directly, skipping the GIVEN_UP transition
     *       + cascade. Use when the goal is retired because replacement work covers it (the
     *       replacement carries the obligation; the original criteria are not claimed met).</li>
     * </ul>
     * Throws {@link IllegalArgumentException} for {@link GoalStatus#ACTIVE} — reactivation has
     * its own path ({@link #commands.reactivateGoal(String)}).
     */
    public GoalProgressApplicationResult transitionGoal(String goalId, GoalStatus targetStatus, String resolution) {
        return transitionGoal(goalId, targetStatus, resolution, null);
    }

    /**
     * SUBSUMED-aware overload — when {@code targetStatus} is {@link GoalStatus#SUBSUMED}, the
     * supplied {@link SubsumptionReason} is stored as goal metadata under
     * {@link SubsumptionReason#METADATA_KEY} so consumers can distinguish "replaced by other
     * work" from "passively covered" without parsing the free-text resolution. Ignored for
     * non-SUBSUMED transitions.
     */
    public GoalProgressApplicationResult transitionGoal(String goalId, GoalStatus targetStatus, String resolution,
                                                        SubsumptionReason subsumptionReason) {
        if (goalId == null || targetStatus == null) {
            log.warn("transitionGoal: null goalId or targetStatus (goalId={}, targetStatus={})", goalId, targetStatus);
            return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
        }
        if (targetStatus == GoalStatus.ACTIVE) {
            throw new IllegalArgumentException(
                    "transitionGoal: ACTIVE is not a terminal transition — use commands.reactivateGoal(id)");
        }
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) {
            log.warn("transitionGoal: unknown goalId={}", goalId);
            return new GoalProgressApplicationResult(goalId, false, current.id(), current.id(), false);
        }

        return switch (targetStatus) {
            case COMPLETED -> {
                // T4-CU: the refutation check lives in markGoalCompleted, which BOTH completion
                // paths reach — this one and promoteCurrentSubGoal, which calls it directly.
                // Placing it here alone left the primary path uncovered.
                Optional<ClaimRefutation> refuted = closureClaims.refuteClosureClaim(goalId);
                if (refuted.isPresent()) {
                    yield closureClaims.refuseClosure(goalId, refuted.get());
                }
                yield applyGoalProgress(goalId, GoalProgressState.FULFILLED, resolution);
            }
            case GIVEN_UP -> applyGoalProgress(goalId, GoalProgressState.GIVEN_UP, resolution);
            case SUBSUMED -> commands.transitionToSubsumed(g, resolution, subsumptionReason);
            // ACTIVE handled above; exhaustive switch over the remaining cases.
            case ACTIVE -> throw new IllegalStateException("unreachable");
        };
    }

    public boolean promoteCurrentSubGoal() {
        String completedId = current.id();

        if (completedId == null || !tree.goals.containsKey(completedId)) {
            log.warn("Tried to promote a null or unknown currentSubGoalId.");
            String recovered = current.toFirstActiveLeaf(tree.order()); // attempt recovery
            if (recovered != null) commands.ensureAttemptIdsFor(recovered);
            commands.persist();
            return false;
        }

        if (completedId.equals(tree.rootId) && tree.getSubGoals(tree.rootId).isEmpty()) {
            log.info("Root goal has no subgoals; skipping promotion.");
            return false;
        }

        MarkCompletedResult completionResult = markGoalCompleted(completedId, pendingFulfillmentResolution);

        // T1-ET Part B: T1-DD refusal already re-pointed currentSubGoalId to a safe active leaf
        // and persisted to graph. Falling through to nextAfter / firstActiveLeaf
        // / `currentSubGoalId = next` would clobber that pointer (often to null), then T1-DB's
        // null-recovery would re-pick the parent itself, and the next cycle re-enters T3-BL early-exit
        // on the same parent — the zero-work loop documented in
        // `behaviour-2026-05-25_00-31-18.ndjson`.
        switch (completionResult) {
            case MarkCompletedResult.RefusedActiveDescendants refused -> {
                // EVOLUTION_NOOP wipe still belongs to "we moved past the previous subgoal"; we did,
                // just via the T1-DD repoint rather than the standard promotion path.
                if (tree.cycleContext != null) {
                    tree.cycleContext = tree.cycleContext.consumeRequest(BasicSignals.EVOLUTION_NOOP);
                }
                return true;
            }
            case MarkCompletedResult.RefusedClaimRefuted refuted -> {
                // T4-CU: the work is not done, so the loop stays on it. currentSubGoalId is left
                // where it was, deliberately — advancing would leave the defect with nothing
                // pointing at it, which is how the measured chain ended.
                //
                // Returns FALSE, unlike the T1-DD branch above: that one returns true because it
                // genuinely did move past the subgoal, just via a repoint rather than the standard
                // path. Nothing was adopted here. No production caller reads this value today
                // (the one in applyGoalProgress discards it), so this is about not misleading the
                // first one that does.
                log.warn("T4-CU: not promoting past {} — its own acceptance criteria are contradicted"
                        + " by the running artifact", refuted.goalId());
                // T2-FB: the banked pass-map belongs to the claim that was just refuted, so it is
                // hypothesis rather than fact and must be re-earned. Without this the criteria stay
                // banked, T3-BL's "all criteria banked" early exit re-declares FULFILLED next cycle,
                // T4-CU refuses again, and the loop spins with zero work — measured in run
                // 2026-08-01_19-29-42 as 78 early exits on ONE subgoal, 148 package-gate runs
                // against 26 in a comparable run, ~16 of its 50 minutes, ended by the T4-I brake.
                //
                // Same correction, same reason, as the closure-edge reopen path and the T4-CD
                // resume re-grounding: a contradicted bank is dropped so the loop's own
                // verification re-derives it. Dropping the WHOLE map rather than the one refuted
                // criterion is deliberate — the refutation arrives as prose from a port that does
                // not name which criterion failed, and matching it back to one would be code
                // consuming prose for control flow. Re-verifying a criterion that did hold costs a
                // re-check; trusting one inside a refuted claim is how false completions happen.
                commands.clearCriteriaBankAfterRefutation(refuted.goalId(), refuted.refutation().refutedCriteria());
                closureClaims.injectClaimRefutationRepair(refuted.goalId(), refuted.refutation());
                return false;
            }
            case MarkCompletedResult.RefusedByKernel refused -> {
                commands.clearCriteriaBankAfterRefutation(refused.goalId());
                return false;
            }
            case MarkCompletedResult.Completed completed -> { /* standard promotion continues below */ }
            case MarkCompletedResult.UnknownGoal unknown -> { /* nothing happened; fall through */ }
        }

        NextGoalSelection.AfterFinished after = tree.order().afterFinished(completedId);
        String next = after.next();

        // Nothing follows and the branch was never re-planned: the planner fills the parent first.
        boolean plannerWasCalled = false;
        int plannerInjectedCount = 0;
        String parentId = after.planUnder();
        if (parentId != null) {
            // T1-DH: before invoking the planner, give the root a chance to auto-complete on
            // the just-finished first wave. If the ratio of COMPLETED first-wave children is
            // already above the threshold, marking the root terminal here avoids an entire
            // re-plan wave whose subgoals would only paraphrase already-completed work.
            autoCompleteRootIfSatisfied();
            GoalEntity rootGoal = tree.rootId != null ? tree.goals.get(tree.rootId) : null;
            if (rootGoal != null && rootGoal.getStatus() != GoalStatus.ACTIVE) {
                log.info("T1-DH: skipping re-plan under [{}] — root [{}] became {} via pre-plan auto-complete",
                        parentId, tree.rootId, rootGoal.getStatus());
            } else {
                plannerInjectedCount = planningCallback.planInto(tree.cycleContext, parentId);
                plannerWasCalled = true;
                commands.markPlannedOnce(parentId);
                next = tree.order().nextAfter(parentId);
            }
        }

        // If still null, try global search
        if (next == null) {
            next = tree.order().firstActiveLeaf(tree.rootId);
        }

        // Set current or null if truly done
        current.point(next);

        if (next != null) {
            commands.ensureAttemptIdsFor(next);
        }

        // T1-EE Fix #2: a stale EVOLUTION_NOOP must not outlive the subgoal it was emitted for.
        // Belt-and-braces with the subGoalId stamp check in CycleCoordinator.
        if (tree.cycleContext != null) {
            tree.cycleContext = tree.cycleContext.consumeRequest(BasicSignals.EVOLUTION_NOOP);
        }

        // T1-BK: if the planner was invoked but injected nothing (all proposals blocked by
        // deduplication), do NOT auto-complete the root — the system cannot distinguish
        // "genuinely done" from "planner tried to add work but was deduped".
        // Instead, surface REPLAN_REQUESTED so the next cycle re-attempts planning.
        if (plannerWasCalled && plannerInjectedCount == 0) {
            log.warn("planInto returned 0 injected subgoals — skipping autoCompleteRootIfSatisfied and raising REPLAN_REQUESTED");
            if (tree.cycleContext != null) {
                tree.cycleContext = tree.cycleContext.issueRequest(
                        com.walpro.autobuilder.run.ChannelRequest.of(
                                BasicSignals.REPLAN_REQUESTED, 1.0, "planInto-deduped",
                                com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
            }
        } else {
            autoCompleteRootIfSatisfied();
        }

        // T5-I: the pointer advanced past a completed leaf — the promotion event. The T1-DD
        // refusal path returned earlier (its repoint is a guard_violated, not a promotion).
        if (commands.behaviourLogger != null) {
            commands.behaviourLogger.subgoalPromoted(
                    tree.cycleContext != null ? tree.cycleContext.cycleName() : null,
                    completedId, current.id());
        }

        commands.persistPointersToGraph();
        commands.persist();

        return true;
    }

    /**
     * Settles the pointer when nothing is current, and returns the current subgoal after it: active work left (a
     * replacement under a given-up parent, T1-DB) becomes current; with none left, the root's closure is decided
     * (T1-CN, T1-CJ) unless a re-plan is pending (T1-BK). The cycle calls this at its boundary and after applying a
     * goal's progress, the planner after pruning; before T4-MD step 3 every read of the current subgoal did it, so a
     * reader could close the root (landIntent did, refactoring notes 2026-12-07).
     */
    public synchronized GoalView settleCurrentSubGoal() {
        if (tree.goals.size() == 1 && tree.rootId != null && tree.goals.get(tree.rootId).getStatus() == GoalStatus.ACTIVE) {
            return null;
        }
        if (current.id() == null) {
            GoalEntity root = tree.rootId != null ? tree.goals.get(tree.rootId) : null;
            if (root != null && root.getStatus() == GoalStatus.COMPLETED) {
                log.info("currentSubGoalId is null — root goal is COMPLETED, loop should halt.");
            } else if (root != null && root.getStatus() == GoalStatus.GIVEN_UP) {
                // T1-CB: root was already given up by T1-BZ — do NOT clobber back to COMPLETED.
                // Clobbering overwrites the GIVEN_UP decision, causing T1-BH to see COMPLETED and
                // emit GOAL_FULFILLED instead of GOAL_EXHAUSTED.
                log.info("currentSubGoalId is null — root goal is GIVEN_UP (exhausted), loop should halt.");
            } else {
                // T1-DB: active replacement subgoals may exist under GIVEN_UP parents (T1-CP
                // nesting). firstActiveLeaf skips GIVEN_UP nodes so it won't find them;
                // getRemainingGoals() correctly returns fresh replacements via the isStaleOrphan
                // filter. Advance the pointer before falling through to completion logic.
                String recovered = current.recoverWhenNone(tree.remainingGoalEntities(), tree.order());
                if (recovered != null) {
                    log.info("T1-DB: recovered null currentSubGoalId — advancing to active subgoal [{}]", recovered);
                    commands.ensureAttemptIdsFor(recovered);
                    return tree.goals.get(recovered);
                }
                decideRootWhenNothingIsLeft(root);
            }
            return null;
        }
        return tree.goals.get(current.id());
    }

    /**
     * With nothing current and no active work left, the root's closure is decided (T1-CN, T1-CJ) -- unless a re-plan is
     * pending (T1-BK): the selection found nothing, closure decides what that means. Part of settling the pointer at
     * the cycle boundary, never of reading it.
     */
    private void decideRootWhenNothingIsLeft(GoalEntity root) {
        log.warn("currentSubGoalId is null — no active subgoals remain; replanning may be needed.");
        // T1-CN: if all direct children are already terminal and REPLAN_REQUESTED was NOT
        // set by a dedup-blocked planner injection this cycle, the signal is stale — the
        // backlog is empty because all work finished, not because dedup blocked injection.
        // Exception: source "planInto-deduped" means T1-BK just fired; respect that guard.
        if (root != null && allDirectChildrenTerminal()) {
            com.walpro.autobuilder.run.ChannelRequest replanRequest = tree.cycleContext != null
                    ? tree.cycleContext.peekRequest(BasicSignals.REPLAN_REQUESTED) : null;
            boolean dedupBlockedThisCycle = replanRequest != null
                    && "planInto-deduped".equals(replanRequest.source());
            if (!dedupBlockedThisCycle) {
                log.warn("T1-CN: all direct children terminal and REPLAN_REQUESTED is not dedup-sourced — bypassing replanPending guard, delegating to autoCompleteRootIfSatisfied.");
                autoCompleteRootIfSatisfied();
                return;
            }
            log.debug("T1-CN: all direct children terminal but REPLAN_REQUESTED source is planInto-deduped — respecting T1-BK guard.");
        }
        // T1-BK: do not auto-complete root if REPLAN_REQUESTED is pending — the null pointer
        // is due to deduplication blocking injection, not genuine completion.
        boolean replanPending = tree.cycleContext != null
                && tree.cycleContext.hasOpenRequest(BasicSignals.REPLAN_REQUESTED);
        if (root != null && !replanPending) {
            // T1-CJ: delegate to autoCompleteRootIfSatisfied() so that a majority-GIVEN_UP
            // set of subgoals escalates to GIVEN_UP root + GOAL_EXHAUSTED rather than
            // unconditionally marking COMPLETED (which triggered GOAL_FULFILLED on scope thrash).
            log.warn("no active subgoals remain; delegating root completion decision to autoCompleteRootIfSatisfied.");
            autoCompleteRootIfSatisfied();
        }
    }

    private boolean allDirectChildrenTerminal() {
        if (tree.rootId == null) return false;
        List<GoalEntity> directChildren = tree.subGoalEntities(tree.rootId);
        if (directChildren.isEmpty()) return false;
        return directChildren.stream().allMatch(g -> g.getStatus() != GoalStatus.ACTIVE);
    }

    /** Called by the planner agent before its first tree mutation. Pair with {@link #endPlanning()} in a finally block. */
    public void beginPlanning() {
        planningInProgress = true;
    }

    /** Called by the planner agent after its last tree mutation (always — also on failure paths). */
    public void endPlanning() {
        planningInProgress = false;
    }

    /**
     * T2-DR: observation-ledger closure. Root reaches COMPLETED iff every subgoal in its tree
     * is one of: (a) COMPLETED with all {@code criteriaPassStatus} entries true; (b) {@link
     * GoalStatus#SUBSUMED}. Any other terminal state (GIVEN_UP with at least one unmet
     * criterion, or a subgoal lacking declared {@code acceptanceCriteria}) blocks closure.
     * <p>
     * When every descendant is terminal but at least one blocks, root flips to GIVEN_UP
     * and a {@code GOAL_EXHAUSTED} signal is raised. Replaces the previous first-wave
     * completion-ratio rule (which let later-wave features go uncounted).
     */
    public void autoCompleteRootIfSatisfied() {
        // Replan atomicity: while the planner is mid-execution (prune already applied, injection
        // not yet), the active set is transiently empty — completing the root here is the
        // observed 2026-06-08 23:53:26 false positive (root COMPLETED, then the same replan
        // injected four new subgoals). Defer; the post-planning call sites re-evaluate.
        if (planningInProgress) {
            log.info("autoCompleteRootIfSatisfied deferred — replan in flight (prune-then-inject is not atomic)");
            return;
        }

        GoalEntity root = tree.rootGoalEntity();
        if (root == null || root.getStatus() != GoalStatus.ACTIVE) return;
        rootClosure.attemptIfDue(root, tree.goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && tree.isDescendantOf(g, root.getId()))
                .toList());
    }

    /** T2-EH: outcome of {@link #verifyAndPromoteBeforePause(CycleContextData)}. */
    public record VerifyBeforePauseResult(boolean rootCompleted, int promoted) {
        public boolean madeProgress() {
            return rootCompleted || promoted > 0;
        }
    }

    /**
     * T2-EH / T4-BP (promoting direction): verify-before-pause at the convergence-stall edge.
     *
     * <p>A T4-I convergence-stall or T1-EI planner-empty halt would otherwise abandon a
     * near-complete artifact WITHOUT ever asking "is it actually done?". The mechanism the brake
     * catches is real (2026-06-24 76-cycle run): merges keep landing but subgoals stop being
     * promoted — the evaluator banks an internal-structure criterion as ✗ even though the
     * behaviour is present, or the final code is never re-graded against the banked status — so
     * {@link #autoCompleteRootIfSatisfied()} never runs (it early-returns while any subgoal is
     * ACTIVE) and the brake just halts.
     *
     * <p>This method closes that gap: before such a halt, re-verify every ACTIVE leaf subgoal's
     * acceptance criteria against the <i>current</i> output (the same focused LLM pass the
     * exhaustion-rescue uses) and promote the ones that pass — including those whose criteria are
     * already banked but were never promoted — then attempt root completion through the existing
     * completion-edge gates. Returns {@link VerifyBeforePauseResult#rootCompleted()} when the root
     * reached COMPLETED (caller must not halt) and the count promoted (caller may reset the stall
     * counter rather than halt when any progress was made).
     *
     * <p>Conservative: promotes only on an all-criteria-pass result; abstains (no promotion) on
     * empty/failed verification, so a transient LLM hiccup never falsely completes a subgoal.
     */
    public VerifyBeforePauseResult verifyAndPromoteBeforePause(CycleContextData context) {
        GoalEntity root = tree.rootGoalEntity();
        if (root == null) return new VerifyBeforePauseResult(false, 0);
        if (root.getStatus() == GoalStatus.COMPLETED) return new VerifyBeforePauseResult(true, 0);
        if (root.getStatus() != GoalStatus.ACTIVE) return new VerifyBeforePauseResult(false, 0);

        // Snapshot active leaves up front — promotion mutates goalMap statuses.
        List<GoalEntity> activeLeaves = tree.goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL
                        && g.getStatus() == GoalStatus.ACTIVE
                        && tree.isDescendantOf(g, root.getId())
                        && tree.hasNoActiveDescendants(g.getId()))
                .toList();

        int promoted = 0;
        for (GoalEntity sg : activeLeaves) {
            // Already banked but never promoted is the brake's "merges land, no promotion" case.
            var done = rootClosure.doneByEvidence(sg, context);
            if (done.isEmpty()) continue;
            applyGoalProgress(sg.getId(), GoalProgressState.FULFILLED, done.get() == ClosureEvaluator.DoneBy.BANKED
                    ? "T2-EH: criteria already banked — promoted before convergence-stall pause"
                    : "T2-EH: acceptance criteria verified against current code before pause");
            promoted++;
        }
        if (promoted > 0) {
            log.info("T2-EH: verify-before-pause promoted {} of {} active leaf subgoal(s) against current code",
                    promoted, activeLeaves.size());
        }

        // Attempt root completion now that done-but-unbanked subgoals are promoted. autoComplete
        // early-returns while any subgoal is still ACTIVE, so this completes the root only when the
        // residual active set is empty (genuinely done) AND the completion-edge gates pass.
        autoCompleteRootIfSatisfied();
        GoalEntity after = tree.rootGoalEntity();
        boolean completed = after != null && after.getStatus() == GoalStatus.COMPLETED;
        return new VerifyBeforePauseResult(completed, promoted);
    }

    /**
     * T4-DY: before the planner retires a subgoal as superseded, asks whether its work is DONE -- its
     * criteria banked, or verified against the code as it stands now (the same check T2-EH's
     * verify-before-pause makes). If so the subgoal is fulfilled, and true is returned: the planner must
     * not prune it. Rewriting a plan cannot un-observe a success any more than a failure.
     *
     * <p>receiver-questions run 2026-09-29_12-49-16: the main work item's changes merged at 12:52 and
     * 12:55, the run ended at 16/16, and at 12:58:46 the planner pruned that item as "superseded by
     * replanning" -- the root closed on "1 subsumed", and the interface showed the finished work as not done.
     */
    public boolean fulfilledInsteadOfPruned(String subGoalId, CycleContextData context) {
        GoalEntity sg = subGoalId == null ? null : tree.goals.get(subGoalId);
        if (sg == null || sg.getStatus() != GoalStatus.ACTIVE || !tree.hasNoActiveDescendants(subGoalId)) return false;
        var done = rootClosure.doneByEvidence(sg, context);
        if (done.isEmpty()) return false;
        applyGoalProgress(subGoalId, GoalProgressState.FULFILLED, done.get() == ClosureEvaluator.DoneBy.BANKED
                ? "criteria already banked -- fulfilled instead of superseded by replanning"
                : "acceptance criteria verified against current code -- fulfilled instead of superseded by replanning");
        return true;
    }

    /**
     * T2-AL: per-parent exhaustion pattern detection.
     * Fires when a strict majority (> 50%) of the parent's direct children are GIVEN_UP
     * and none are COMPLETED, subject to a minimum floor count.
     * Effective threshold = max(minFloor, ceil(totalChildren × 0.51)).
     * <p>
     * The parent (and its remaining ACTIVE children) are marked GIVEN_UP, and the
     * currentSubGoalId pointer is advanced past the dead branch.
     *
     * @param childId  the child that was just exhausted
     * @param minFloor minimum number of GIVEN_UP children required regardless of family size
     * @return true if the parent was exhausted, false otherwise
     */
    public boolean exhaustParentIfStuck(String childId, int minFloor) {
        GoalEntity child = tree.goals.get(childId);
        if (child == null) return false;
        String parentId = child.getParentId();
        if (parentId == null || parentId.equals(tree.rootId)) return false;

        GoalEntity parent = tree.goals.get(parentId);
        if (parent == null || parent.getStatus() != GoalStatus.ACTIVE) return false;

        List<GoalEntity> siblings = tree.subGoalEntities(parentId);

        List<GoalEntity> regularSiblings = siblings;

        long givenUpCount = regularSiblings.stream().filter(s -> s.getStatus() == GoalStatus.GIVEN_UP).count();
        long completedCount = regularSiblings.stream().filter(s -> s.getStatus() == GoalStatus.COMPLETED).count();
        int effectiveThreshold = GoalRetirement.exhaustionThreshold(regularSiblings.size(), minFloor);

        if (GoalRetirement.parentExhausted(givenUpCount, completedCount, effectiveThreshold)) {
            log.warn("Per-parent exhaustion: {}/{} regular children GIVEN_UP (threshold={}) with no completions under parentId={}. Marking parent GIVEN_UP.",
                    givenUpCount, regularSiblings.size(), effectiveThreshold, parentId);
            String exhaustionRationale = "per-parent exhaustion: " + givenUpCount + "/" + regularSiblings.size()
                    + " regular children given up (threshold=" + effectiveThreshold + ")";
            markGoalGivenUp(parentId, exhaustionRationale); // cascades to remaining ACTIVE children

            // advance currentSubGoalId past the dead branch (mirrors applyGoalProgress GIVEN_UP path)
            String next = current.moveOnFrom(parentId, tree.order());
            if (next != null) commands.ensureAttemptIdsFor(next);
            log.info("Per-parent exhaustion: advanced currentSubGoalId from {} to {}", parentId, next);
            commands.persistPointersToGraph();
            return true;
        }

        // T1-CZ: regular threshold not met because analysis-spawned children were excluded.
        // If all children are terminal and the parent has cumulatively satisfied criteria,
        // promote to FULFILLED so the branch does not strand as ACTIVE with no reachable leaf.
        boolean hasAnalysisChildren = regularSiblings.size() < siblings.size();
        boolean allChildrenTerminal = siblings.stream()
                .allMatch(s -> s.getStatus() != GoalStatus.ACTIVE);
        if (hasAnalysisChildren && allChildrenTerminal && ClosureEvaluator.criteriaMet(tree.goals.get(parentId), tree.getCriteriaPassStatus(tree.goals.get(parentId)))) {
            log.warn("T1-CZ: all children terminal; analysis-spawned children exhausted but parent [{}] has cumulatively satisfied criteria — promoting to FULFILLED.",
                    parentId);
            applyGoalProgress(parentId, GoalProgressState.FULFILLED,
                    "T1-CZ: parent criteria satisfied; analysis-spawned children exhausted");
            return true;
        }

        return false;
    }

    /**
     * T4-EK: a goal a project the loop did not build has already reached -- created under {@code parentId} with the
     * criteria that EARNED it and completed at once. The criteria are kept verbatim (each is the key to the exercise
     * stored for it, which rewriting would orphan) and bound to the specification without asking the model: the
     * specification was composed from them, so none is authored beyond it, and the closure edge exercises all of them.
     */
    public void addEarnedGoal(String id, String description, String parentId, List<String> criteria, String resolution) {
        commands.addSubGoal(id, description, false, parentId, "reverse-engineering", null);
        GoalEntity g = tree.goals.get(id);
        List<String> kept = criteria.stream().filter(c -> c != null && !c.isBlank()).toList();
        Map<String, String> binding = new HashMap<>();
        for (int i = 1; i <= kept.size(); i++) binding.put(String.valueOf(i), "SPEC");
        // T4-MJ: the journal is the source of a goal's criteria; admitted now, or the next recovery takes them back.
        commands.redefine(List.of(GoalCommands.Redefinition.of(g).criteria(kept)
                .planning(planning -> planning.withCriteriaBinding(binding).withEarnedBy("reverse-engineering"))));
        commands.persist();
        try {
            goalGraphService.save(g);
        } catch (org.springframework.web.client.HttpServerErrorException e) {
            log.debug("Neo4j update failed for earned goal {} (ignoring): {}", id, e.getMessage());
        }
        transitionGoal(id, GoalStatus.COMPLETED, resolution);
    }

    /**
     * T2-FL: promote every ACTIVE leaf whose criteria the artifact has already been OBSERVED to
     * satisfy — the direction the loop has never had.
     *
     * <p><b>The asymmetry this closes.</b> {@link RequirementsView#isOpenStructuralRepairLeaf} answers "this leaf
     * is NOT built" and {@link #reconcileCriteriaAgainstStructure} un-banks a criterion the
     * structure refutes. Both run toward refusal. Nothing asks the complement, so the loop can
     * prove a work item unfinished in microseconds and has no path that proves one finished, and
     * a leaf nobody re-checks stays ACTIVE — which does not merely delay the closure edge,
     * it removes it, because {@link #autoCompleteRootIfSatisfied()} early-returns while any
     * subgoal is ACTIVE and every closure gate sits past that line.
     *
     * <p><b>Measured, run {@code 2026-09-22_15-59-33}:</b> {@code terminal=deadline} with a
     * 23/23 artifact, 36 of its 69 cycles spent after the artifact was already complete, and four
     * ACTIVE leaves naming endpoints that artifact served — {@code GET /members/{id}},
     * {@code POST /loans}, {@code POST /loans/{id}/return}, {@code GET /loans?memberId={id}}.
     * Over the last 54 minutes the boot gate probed nine criteria at a time and contradicted
     * none, and none of that reached the leaves.
     *
     * <p><b>Evidence, not inference, and never a new one.</b> The observation is what the
     * per-cycle boot gate already took against the tree on disk. This adds no probe, no build, no
     * model call and no cost — it reads what was spent and thrown away. A criterion that was
     * skipped, unparsed, unprobeable or refused is absent from the observation, so a leaf quoting
     * it is not promoted: an abstention is not a pass ([[project-false-completion-2]]).
     *
     * <p><b>Nothing here knows what kind of target it is holding.</b> The claim is derived by
     * {@code ExercisableCriterionQuery}, which reads a served surface and a terminating one
     * through the same call, so a command-line artifact is promoted on its exit statuses exactly
     * as a service is on its response statuses.
     *
     * <p><b>The structural gate applies only where it can speak.</b> Where the leaf's description
     * names an endpoint and the surface query has a definite opinion, that endpoint must be
     * built: criteria can be stated about one endpoint while the description demands another, and
     * a mapping existing is not the behaviour being right. Where the query has no opinion — a
     * target with no served surface, an ungroundable mapping — it withholds one rather than
     * blocking, which is the same abstain contract the rest of this class keeps.
     *
     * @param observation what the boot gate established on the tree on disk this cycle
     * @return the number of leaves promoted (0 = nothing was provable, the common case)
     */
    public int promoteSatisfiedLeaves(com.walpro.autobuilder.build.BootGate.BootObservation observation) {
        if (exercisableCriterionQuery == null) {
            // Said out loud for the same reason the refusals are: an unwired sweep and a sweep
            // with nothing to consider both promoted nothing, and the whole point of the event is
            // that those must not read alike.
            if (commands.behaviourLogger != null) {
                commands.behaviourLogger.observedLeafPromotion(
                        tree.cycleContext != null ? tree.cycleContext.cycleName() : null,
                        0, 0, 0, 0,
                        List.of("the criterion query is not wired, so no leaf could be judged"));
            }
            return 0;
        }
        // T2-FL: NOT gated on the observation carrying anything. An empty observation still leaves
        // every structural criterion decidable from the sources, and the first shipped version
        // returned here instead — which is precisely why run 2026-09-23_02-48-06 spent its whole
        // length with a built endpoint's coverage item ACTIVE. An abstained observation is a
        // reason to answer less, never a reason to stop reading what needs no observation.
        com.walpro.autobuilder.build.BootGate.BootObservation seen = observation != null
                ? observation
                : com.walpro.autobuilder.build.BootGate.BootObservation.abstained();

        GoalEntity root = tree.rootGoalEntity();
        String specText = commands.purpose().specification();
        Map<String, String> output = tree.cycleContext != null ? tree.cycleContext.previousOutput() : null;

        // Snapshotted before the loop: a promotion re-points currentSubGoalId and can mark
        // ancestors, so iterating the live map while promoting would be reading a tree that the
        // previous iteration changed underneath.
        NextGoalSelection selection = tree.order();
        List<GoalEntity> leaves = tree.goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .filter(g -> !selection.isStaleOrphan(g))
                .filter(g -> tree.getSubGoals(g.getId()).stream()
                        .noneMatch(c -> c.getStatus() == GoalStatus.ACTIVE))
                .toList();

        int promoted = 0;
        int candidates = 0;
        int declined = 0;
        int guardRefused = 0;
        List<String> reasons = new ArrayList<>();
        for (GoalEntity leaf : leaves) {
            if (leaf.getStatus() != GoalStatus.ACTIVE) continue; // a sibling's promotion may have moved it
            List<String> criteria = GoalTree.criteriaTextOf(leaf);
            if (criteria.isEmpty()) continue; // nothing stated is nothing observed
            // Counted here rather than at the filter above: a leaf stating no criteria is not one
            // this sweep declined, it is one the sweep has no question to ask about.
            candidates++;
            Optional<String> refusal = whyNotSatisfied(criteria, specText, seen, output);
            if (refusal.isPresent()) {
                // T2-FL: said out loud, because otherwise "declined" and "never ran" are the same
                // silence. Run 2026-09-23_02-48-06 declined on every cycle and the only way to
                // establish it had run at all was noticing T4-DW logging beside it. The debug line
                // below did NOT achieve that: the runs log at INFO and emit zero DEBUG lines, so
                // run 2026-09-23_17-47-43 reproduced the same ambiguity with this fix in place.
                // The behaviour event below is what carries it; the debug line stays for a
                // developer running the loop at DEBUG.
                log.debug("T2-FL: goalId={} not promoted {} {}", leaf.getId(), "—", refusal.get());
                declined++;
                if (reasons.size() < PROMOTION_REASON_SAMPLE_CAP) {
                    reasons.add(leaf.getId() + " — " + refusal.get());
                }
                continue;
            }
            if (!descriptionSurfaceIsBuilt(leaf, output)) {
                declined++;
                if (reasons.size() < PROMOTION_REASON_SAMPLE_CAP) {
                    reasons.add(leaf.getId() + " — the surface its description names is not built yet");
                }
                continue;
            }

            log.info("T2-FL: goalId={} — the artifact was observed to satisfy all {} of its criteria; promoting [{}]",
                    leaf.getId(), criteria.size(), leaf.getDescription());
            var applied = applyGoalProgress(leaf.getId(), GoalProgressState.FULFILLED);
            if (applied != null && applied.promoted()) {
                promoted++;
            } else if (leaf.getStatus() != GoalStatus.ACTIVE) {
                promoted++; // marked completed off the current branch
            } else {
                log.info("T2-FL: goalId={} stayed ACTIVE — an existing guard refused the promotion, which stands",
                        leaf.getId());
                guardRefused++;
            }
        }
        if (commands.behaviourLogger != null) {
            commands.behaviourLogger.observedLeafPromotion(
                    tree.cycleContext != null ? tree.cycleContext.cycleName() : null,
                    candidates, promoted, declined, guardRefused, reasons);
        }
        return promoted;
    }

    /**
     * Empty when every criterion is satisfied by evidence this cycle already holds; otherwise the
     * reason the first unsatisfied one gives, in the words a reader of the run log needs.
     *
     * <p><b>Two kinds of criterion, two kinds of evidence, and the second was missing until a run
     * showed what it cost.</b> A criterion stating runtime behaviour can only be answered by
     * having ASKED the artifact. A criterion demanding that an endpoint merely EXIST is answered
     * by reading the sources, and no observation could add anything to that answer  {@code —}
     * which is why it must not be gated on one. Run {@code 2026-09-23_02-48-06} spent its whole
     * length with one ACTIVE leaf of the second kind, whose endpoint was built in
     * {@code LoanController} the entire time, and this method as first shipped refused it for want
     * of a behavioural claim it was never going to have.
     */
    private Optional<String> whyNotSatisfied(
            List<String> criteria, String specText,
            com.walpro.autobuilder.build.BootGate.BootObservation observation,
            Map<String, String> output) {
        boolean observedAny = false;
        boolean decidedByFilePresence = false;
        for (String criterion : criteria) {
            // The criterion's own words first: when the probe was handed this very string, that
            // is the most direct evidence there is and no parse can improve on it.
            if (observation.observedPassing(criterion)) {
                observedAny = true;
                continue;
            }

            // T2-FL: a demand that a source FILE exist is decided by the output's file map, as an
            // endpoint's existence is decided by its mappings. Run 2026-09-23_21-22-40 declined
            // every sweep on "Create MemberService.java"-shaped criteria while the artifact ran.
            Optional<String> demandedFile = sourceFileWhoseExistenceIsDemanded(criterion);
            if (demandedFile.isPresent()) {
                // Null is unreadable; an EMPTY map is a tree with nothing written yet, where the
                // file is simply absent (flightsim 2026-09-24 was told "could not be read" twice).
                if (output == null) {
                    return Optional.of("the output file map could not be read, so \"" + criterion + "\" is undecided");
                }
                if (!outputHoldsFile(output, demandedFile.get())) {
                    return Optional.of(demandedFile.get() + " is still absent from the output");
                }
                decidedByFilePresence = true;
                continue;
            }

            // A demand that an endpoint EXIST is decided by the sources, not by a probe.
            Optional<com.walpro.autobuilder.structure.Endpoint> demanded =
                    requirements.endpointWhoseExistenceIsDemanded(criterion);
            if (demanded.isPresent()) {
                Optional<Boolean> built = endpointSurfaceQuery.isBuilt(demanded.get(), output);
                if (built.isEmpty()) {
                    return Optional.of("the built surface could not be read, so \"" + criterion + "\" is undecided");
                }
                if (!built.get()) {
                    return Optional.of(demanded.get() + " is still absent from the output");
                }
                continue;
            }

            Optional<String> claim = exercisableCriterionQuery.claimOf(criterion, specText);
            if (claim.isEmpty()) {
                return Optional.of("no probe of any shape can read a claim out of \"" + criterion + "\"");
            }
            if (!observation.observedClaimPassing(claim.get())) {
                return Optional.of(claim.get() + " was not among the claims this observation judged");
            }
            observedAny = true;
        }
        // A file that exists is not work that is done: the leaf that demands it usually demands
        // what the file must CONTAIN, and a stub satisfies existence ([[project-false-completion-unmasked]]).
        // So file presence may complete a leaf's reading only beside a claim observed on the
        // running artifact — never as the whole evidence.
        if (decidedByFilePresence && !observedAny) {
            return Optional.of("its only evidence would be that files exist — no claim of it was observed on the running artifact");
        }
        return Optional.empty();
    }

    // A path or file name with an extension, optionally in backticks.
    private static final String FILE_TOKEN = "`?([\\w./-]+\\.[A-Za-z]\\w*)`?";

    private static final java.util.regex.Pattern CREATE_FILE = java.util.regex.Pattern.compile(
            "^(?:Create|Add)\\s+" + FILE_TOKEN + "\\s*\\.?$");

    private static final java.util.regex.Pattern FILE_EXISTS = java.util.regex.Pattern.compile(
            "^(?:The\\s+file\\s+)?" + FILE_TOKEN + "\\s+exists(?:\\s+(?:at|in|under)\\s+`?([\\w./-]+?)`?)?\\s*\\.?$");

    private static final String TYPE_KIND = "(?:Java\\s+)?(?:class|interface|type|record|enum|file)";

    private static final java.util.regex.Pattern TYPE_EXISTS_AT = java.util.regex.Pattern.compile(
            "^An?\\s+(?:" + TYPE_KIND + "\\s+`?(\\w+)`?|`?(\\w+)`?\\s+" + TYPE_KIND + ")"
                    + "\\s+exists\\s+(?:at|in|under)\\s+`?([\\w./-]+?)`?\\s*\\.?$");

    /**
     * T2-FL: the source file a criterion demands exist, when the criterion says NOTHING else —
     * the whole sentence must be one of three shapes, so a criterion that also states what the
     * file must do is never read as mere existence. Returns a path fragment: a file name, a
     * relative path, or a directory joined to a type name with a trailing dot (any extension).
     */
    public static Optional<String> sourceFileWhoseExistenceIsDemanded(String criterion) {
        if (criterion == null) return Optional.empty();
        String text = criterion.strip();
        java.util.regex.Matcher m = CREATE_FILE.matcher(text);
        if (m.matches()) return Optional.of(m.group(1));
        m = FILE_EXISTS.matcher(text);
        if (m.matches()) {
            String file = m.group(1);
            String dir = m.group(2);
            if (dir == null || file.contains("/")) return Optional.of(file);
            String where = trimSlashes(dir);
            // "X.java exists at a/b/X.java" names the file twice — the location already is it.
            if (where.equals(file) || where.endsWith("/" + file)) return Optional.of(where);
            return Optional.of(where + "/" + file);
        }
        m = TYPE_EXISTS_AT.matcher(text);
        if (m.matches()) {
            String type = m.group(1) != null ? m.group(1) : m.group(2);
            String where = trimSlashes(m.group(3));
            String last = where.substring(where.lastIndexOf('/') + 1);
            if (last.startsWith(type + ".")) return Optional.of(where);
            if (last.contains(".")) return Optional.empty(); // a file that is not the named type's
            if (!where.contains("/")) return Optional.empty(); // a package name, not a path
            return Optional.of(where + "/" + type + ".");
        }
        return Optional.empty();
    }

    private static String trimSlashes(String s) {
        String out = s;
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        while (out.startsWith("/")) out = out.substring(1);
        return out;
    }

    /** A fragment ending in '.' matches any extension; otherwise exact name or path-suffix match. */
    static boolean outputHoldsFile(Map<String, String> output, String fragment) {
        for (String path : output.keySet()) {
            String p = path.replace('\\', '/');
            if (fragment.endsWith(".")) {
                int slash = p.lastIndexOf('/');
                String withoutExt = p.contains(".") ? p.substring(0, p.lastIndexOf('.') + 1) : p;
                if (withoutExt.equals(fragment) || withoutExt.endsWith("/" + fragment)) return true;
                if (slash < 0 && withoutExt.equals(fragment)) return true;
            } else if (p.equals(fragment) || p.endsWith("/" + fragment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Where the leaf's description names an endpoint the surface query has a definite opinion
     * about, that opinion must be "built". No opinion — including every target with no served
     * surface at all — withholds the gate rather than closing it.
     */
    private boolean descriptionSurfaceIsBuilt(GoalEntity leaf, Map<String, String> output) {
        if (endpointSurfaceQuery == null) return true;
        if (output == null || output.isEmpty()) return true;
        for (var endpoint : endpointSurfaceQuery.declaredInSpec(leaf.getDescription())) {
            Optional<Boolean> built = endpointSurfaceQuery.isBuilt(endpoint, output);
            if (built.isPresent() && !built.get()) {
                log.info("T2-FL: goalId={} not promoted — its criteria were observed passing but {} has no request mapping in the output",
                        leaf.getId(), endpoint);
                return false;
            }
        }
        return true;
    }

    /**
     * T2-EL: criteria phrased as an absence requirement ("does not expose DELETE /x") are
     * satisfied by a missing endpoint — the structural reconciliation abstains on them.
     */
    private static final java.util.regex.Pattern NEGATED_CRITERION_TEXT =
            java.util.regex.Pattern.compile("(?i)\\b(no|not|never|without|cannot)\\b");

    /**
     * T2-EL: reconciles this goal's acceptance criteria against the structural view before a
     * FULFILLED application banks them. A criterion whose text names a verb-qualified endpoint
     * (e.g. the D2 work-item criterion "A request mapping for POST /loans exists in the
     * application sources") is decidable by {@code EndpointSurfaceQuery}: when the query
     * definitively reads that endpoint as NOT built, the text/LLM read loses — a banked
     * {@code true} is corrected to {@code false} and the criterion counts as contradicted so
     * the caller refuses the promotion. Run 20: T3-BL's early exit read the banked criterion
     * as MET every cycle while the D2 closure guard correctly read the same sources as ABSENT;
     * neither side corrected the other, and the leaf could neither close nor be worked —
     * 283 identical cycles. Correcting the bank here makes {@code allCriteriaDefinedAndBanked}
     * false on the next cycle, so the early exit yields to ordinary agent execution.
     *
     * <p>Abstain rules (a wrong un-bank is the false-give-up direction, so only a definitive
     * structural ABSENT contradicts): structure query disabled or absent → 0; no output on the
     * current cycle context → 0; criterion names no verb-qualified endpoint → skipped; negated
     * phrasing → skipped; built set ungroundable ({@code isBuilt} abstains) → skipped.
     *
     * @return the number of contradicted criteria (0 = nothing structurally refutable)
     */
    public int reconcileCriteriaAgainstStructure(String goalId) {
        if (endpointSurfaceQuery == null) return 0;
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null || goal.getMetadata() == null) return 0;
        Object raw = goal.getAcceptanceCriteria();
        if (!(raw instanceof List<?> criteria) || criteria.isEmpty()) return 0;
        Map<String, String> output = requirements.outputNow();
        if (output == null || output.isEmpty()) return 0; // cannot see the artifact — no opinion

        Map<Integer, Boolean> passStatus = tree.getCriteriaPassStatus(goal);
        int contradicted = 0;
        boolean bankCorrected = false;
        for (int i = 1; i <= criteria.size(); i++) {
            Object rawCriterion = criteria.get(i - 1);
            if (!(rawCriterion instanceof String text) || text.isBlank()) continue;
            if (NEGATED_CRITERION_TEXT.matcher(text).find()) continue;
            for (var endpoint : endpointSurfaceQuery.declaredInSpec(text)) {
                Optional<Boolean> built = endpointSurfaceQuery.isBuilt(endpoint, output);
                if (built.isPresent() && !built.get()) {
                    contradicted++;
                    Boolean banked = passStatus.get(i);
                    if (banked != null && banked) {
                        passStatus.put(i, false);
                        bankCorrected = true;
                        log.warn("T2-EL: un-banked criterion {} of goalId={} — {} has no request mapping in the output (structure wins over the banked read)",
                                i, goalId, endpoint);
                    }
                    break;
                }
            }
        }
        if (bankCorrected) {
            commands.saveCriteriaPassStatus(goalId, passStatus);
        }
        return contradicted;
    }

    /** The tree as files and contents, for "has it changed since": path order, each content by its hash. */
    private static String treeDigest(Map<String, String> output) {
        StringBuilder sb = new StringBuilder();
        new java.util.TreeMap<>(output).forEach((path, content) ->
                sb.append(path).append('=').append(content == null ? 0 : content.hashCode()).append(';'));
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            return sb.toString(); // every JVM ships SHA-256; the raw text is a correct fallback
        }
    }

    /**
     * T4-EG: a goal a kept import brought that matches nothing in the project, added under {@code parentId} -- with a
     * fresh id, so it belongs to this project's lineage (a reused source id matched the source project's own graph node
     * and re-parented it). Lands COMPLETED when the merged code already meets it.
     *
     * @return the new goal's id
     */
    public String addLandedGoal(String parentId, String description, List<String> criteria, Map<Integer, Boolean> passStatus,
                                boolean met, String inputId, String sourceGoalId) {
        String id = "goal-" + java.util.UUID.randomUUID();
        commands.addSubGoal(id, description, false, parentId, "planner", null);
        commands.updatePlanning(id, planning -> planning.withInputId(inputId).withSourceGoalId(sourceGoalId));
        if (criteria != null && !criteria.isEmpty()) commands.setAcceptanceCriteria(id, criteria);
        if (passStatus != null && !passStatus.isEmpty()) commands.saveCriteriaPassStatus(id, passStatus);
        if (met) {
            GoalEntity g = tree.goals.get(id);
            markGoalCompleted(id, "already met when its import was kept");
        }
        commands.persist();
        return id;
    }

    /**
     * @deprecated External callers must use
     * {@link GoalProgression#transitionGoal(String, GoalStatus, String)} with {@link GoalStatus#COMPLETED} so
     * criteria banking is paired with the status flip. Kept package-private as a cascade /
     * promotion adapter for internal use.
     */
    @Deprecated
    MarkCompletedResult markGoalCompleted(String id) {
        return markGoalCompleted(id, null);
    }

    /** @deprecated see {@link #markGoalCompleted(String)}. */
    @Deprecated
    MarkCompletedResult markGoalCompleted(String id, String resolution) {
        // T1-DD: refuse to mark a node COMPLETED while any direct descendant is ACTIVE.
        // Otherwise children become unreachable — getRemainingGoals filters them out via the
        // now-COMPLETED parent and firstActiveLeaf cannot re-enter through a terminal
        // ancestor — so the dead branch silently drops out of the active backlog and the
        // first-wave completion ratio drifts off the actual tree state.
        // T1-ET Part B: returns a structured {@link MarkCompletedResult} so callers
        // (promoteCurrentSubGoal, applyGoalProgress) can distinguish a real flip from a
        // T1-DD refusal — previously the refusal was a silent side-effect on
        // {@code currentSubGoalId} that callers clobbered immediately after.
        GoalEntity g = tree.goals.get(id);
        if (g == null) {
            return new MarkCompletedResult.UnknownGoal(id);
        }
        long activeChildren = tree.getSubGoals(id).stream()
                .filter(c -> c.getStatus() == GoalStatus.ACTIVE)
                .count();
        if (activeChildren > 0) {
            String activeLeaf = tree.order().firstActiveLeaf(id);
            log.warn("T1-DD: refusing to mark [{}] COMPLETED — {} active descendants. Re-pointing currentSubGoalId to next active leaf {}.",
                    id, activeChildren, activeLeaf);
            if (commands.behaviourLogger != null) {
                String cycleId = tree.cycleContext != null ? tree.cycleContext.cycleName() : "unknown";
                commands.behaviourLogger.guardViolated(cycleId, "T1-DD",
                        "refused COMPLETED on goalId=" + id + " with " + activeChildren + " active descendants; repointing to " + activeLeaf);
            }
            if (activeLeaf != null && !activeLeaf.equals(current.id())) {
                current.point(activeLeaf);
                commands.ensureAttemptIdsFor(activeLeaf);
                commands.persistPointersToGraph();
            }
            return new MarkCompletedResult.RefusedActiveDescendants(id, activeLeaf, activeChildren);
        }
        // T4-CU: the last point before the flip, and the one both completion paths reach —
        // transitionGoal(COMPLETED) arrives via applyGoalProgress, promoteCurrentSubGoal calls
        // here directly. A claim the running artifact contradicts must not become a banked fact:
        // run 2026-07-30_21-25-43 closed a validation subgoal whose criteria said POST /books
        // answers 400 while the endpoint answered 201, and the banked tick then starved the
        // parent that had correctly diagnosed the same defect.
        //
        // The verifier only ever refutes — silence means "not checked" as often as "holds" — so
        // this can turn a false COMPLETED into an honest still-ACTIVE and can never block a
        // closure on absence of evidence.
        Optional<ClaimRefutation> refuted = closureClaims.refuteClosureClaim(id);
        if (refuted.isPresent()) {
            closureClaims.recordRefutedClosure(id, refuted.get());
            return new MarkCompletedResult.RefusedClaimRefuted(id, refuted.get());
        }

        var refusal = completeJournalGoal(g, resolution);
        if (refusal.isPresent()) {
            log.info("Goal {} awaits kernel fulfillment: {}", id, refusal.get());
            return new MarkCompletedResult.RefusedByKernel(id, refusal.get());
        }
        commands.bankAllCriteriaTrueIfDefined(id);
        commands.applyCommittedStatus(g);
        commands.persist();
        if (resolution != null) {
            goalGraphService.markCompleted(id, resolution);
        } else {
            goalGraphService.markCompleted(id);
        }
        return new MarkCompletedResult.Completed(id);
    }

    /** What a judgement is made for when {@code goal} closes on it: that goal, else the root above it. */
    private com.walpro.autobuilder.port.CapabilityRunner.Scope closing(GoalView goal) {
        return new com.walpro.autobuilder.port.CapabilityRunner.Scope("closing " + goal.getId(),
                java.util.stream.Stream.of(goal.getId(), tree.rootId).filter(java.util.Objects::nonNull).distinct().toList());
    }

    private Optional<String> completeJournalGoal(GoalEntity goal, String resolution) {
        // T1-HN: an item raised from an observation and declaring no criteria is judged on its objective -- the defect
        // it was raised for, which a reading of the files cannot confirm. When its closure re-check has just seen the
        // application serve cleanly, that observation is the evidence (run 2026-12-07_22-58-07: a fixed 404 item
        // stayed open after a clean boot because the model could not confirm the defect's wording).
        var servedOn = closureClaims.consumeServedCleanly(goal.getId());
        // T4-MG: the clean look is evidence only for the inputs it was made on; on any other it is like an abstained
        // look, and the ordinary check below decides.
        if (servedOn.isPresent() && commands.declaredCriteria(goal).isEmpty() && commands.publishedOn(servedOn.get())) {
            return commands.close(goal, resolution,
                    "Observed: the application served every endpoint the specification names", servedOn.get(),
                    (criteria, files) -> true);
        }
        if (criteriaVerificationService == null) return Optional.of("Published-tree criteria verifier is unavailable");
        return commands.close(goal, resolution, "Confirmed against published inputs", null, (criteria, files) -> {
            var result = criteriaVerificationService.verifySecondOpinion(closing(goal), goal.getDescription(), criteria, files);
            return result.answered() && result.unconfirmed().isEmpty() && result.outsideTree().isEmpty();
        });
    }

    /**
     * @deprecated External callers must use
     * {@link GoalProgression#transitionGoal(String, GoalStatus, String)} — pass
     * {@link GoalStatus#GIVEN_UP} when criteria are genuinely unmet, or
     * {@link GoalStatus#SUBSUMED} when retiring the goal because replacement work covers it.
     * Kept package-private as a cascade adapter.
     */
    @Deprecated
    void markGoalGivenUp(String id) {
        markGoalGivenUp(id, null);
    }

    /** @deprecated see {@link #markGoalGivenUp(String)}. */
    @Deprecated
    void markGoalGivenUp(String id, String resolution) {
        GoalEntity g = tree.goals.get(id);
        if (g == null) return;
        commands.recordGoalDisposition(g, GoalDisposition.ABANDONED, List.of(), resolution);
        commands.persist();

        if (g != null) {
            // T6-T: what the operator's suite said of the tree this was given up on -- the root give-up
            // asks whether the tree has moved past it since.
            if (g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.GIVEN_UP && suiteMeasure != null) {
                com.walpro.autobuilder.run.build.TreeTestMeasure atGiveUp = suiteMeasure.ofTree();
                if (atGiveUp != null) {
                    g.getMetadata().put(GoalWorkingState.SUITE_AT_GIVE_UP_COMPILES, atGiveUp.testsCompile());
                    g.getMetadata().put(GoalWorkingState.SUITE_AT_GIVE_UP_FAILING, atGiveUp.failing());
                }
            }
            goalGraphService.save(g); // properties-only update of status + resolution
            // T1-CA + T1-EJ: cascade GIVEN_UP to direct ACTIVE children, but skip merge-bearing
            // descendants — children with mergeCount > 0 and no postponed give-ups
            // carry real merged work and must not be silently wiped. They may still exhaust
            // naturally via the per-parent exhaustion path. Mirrors the isMergeBearingProtected
            // criterion at line ~374.
            for (GoalEntity child : tree.subGoalEntities(id)) {
                if (child.getStatus() != GoalStatus.ACTIVE) continue;
                if (GoalRetirement.keepsMergedWork(child.getMergeCount(),
                        tree.getGoalMetadataInt(child, GoalWorkingState.POSTPONED_GIVE_UPS))) {
                    // T1-EK: reparent merge-bearing protected children so the loop can still reach them.
                    String adopted = adoptStrandedChild(child, id, resolution);
                    log.info("markGoalGivenUp cascade: goalId={} PROTECTED (mergeCount={}, parent={}) — adopted to ancestorId={}",
                            child.getId(), child.getMergeCount(), id, adopted);
                    continue;
                }
                log.info("markGoalGivenUp cascade: goalId={} marked GIVEN_UP (parent={})", child.getId(), id);
                markGoalGivenUp(child.getId(), "cascade from parent: " + (resolution != null ? resolution : "given up"));
            }
        }
    }

    /**
     * T1-EK: when the cascade in {@link #markGoalGivenUp} would strand a merge-bearing
     * child under a GIVEN_UP parent, reparent the child to its closest ACTIVE ancestor
     * (root if none). Records adoption lineage on the child's metadata so the transition
     * is auditable and the {@link NextGoalSelection#isStaleOrphan} guard recognises the child as belonging
     * to the current planning run.
     *
     * <p>Returns the id of the new parent the child was adopted to.
     */
    private String adoptStrandedChild(GoalEntity child, String givenUpParentId, String givenUpResolution) {
        // T4-AJ Part A: prefer a semantically compatible ACTIVE goal anywhere in the tree over
        // the purely structural nearest-ACTIVE-ancestor choice. Candidates exclude descendants
        // of the dying parent (would re-strand the child) and the root. Best-effort: reviewer
        // unavailable / no confident match → fall through to the T1-EK ancestor logic.
        String semanticParentId = findSemanticAdoptiveParent(child, givenUpParentId);

        String targetParentId = GoalRetirement.adoptiveParent(semanticParentId, tree.goals.get(givenUpParentId), tree.goals,
                tree.rootId);

        String originalParentId = child.getParentId();
        // T4-MJ: the journal is the source of a goal's parent; admitted first, or the next recovery moves it back.
        commands.redefine(List.of(GoalCommands.Redefinition.of(child).parent(targetParentId)));

        Map<String, Object> meta = new HashMap<>();
        meta.put("adoptedFromParentId", originalParentId);
        meta.put("adoptionReason", "parent given up: " + (givenUpResolution != null ? givenUpResolution : "given up"));
        // T4-AJ: record how the parent was chosen — semantic (reviewer match) vs structural
        // (nearest ACTIVE ancestor / root fallback).
        meta.put("adoptionSource", semanticParentId != null ? "semantic-reviewer" : "structural-ancestor");
        if (tree.cycleContext != null && tree.cycleContext.cycleName() != null) {
            meta.put("adoptionCycleId", tree.cycleContext.cycleName());
        }
        meta.put("adoptionPlanningRunId", tree.planningRunId);
        // Re-stamp planningRunId so isStaleOrphan no longer flags the adopted child.
        meta.put(GoalWorkingState.PLANNING_RUN, tree.planningRunId);
        commands.putWorkingState(child, meta);

        try {
            goalGraphService.save(child);
            goalGraphService.setParent(child.getId(), targetParentId);
        } catch (org.springframework.web.client.HttpServerErrorException e) {
            log.debug("Neo4j adoption save failed for {} (ignoring): {}", child.getId(), e.getMessage());
        }
        commands.persist();
        return targetParentId;
    }

    /**
     * T4-AJ Part A: consults the shared equivalence reviewer for an ACTIVE goal the orphan's
     * work logically belongs with. Candidates: ACTIVE subgoals that are not the root, not the
     * orphan itself, and not descendants of the dying parent (avoid cycles / re-stranding).
     * Returns the chosen parent id, or {@code null} when the reviewer is unwired, finds no
     * confident match, or the candidate set is empty.
     */
    private String findSemanticAdoptiveParent(GoalEntity child, String givenUpParentId) {
        if (goalAdoptionService == null) return null;
        List<GoalEntity> candidates = tree.goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE)
                .filter(g -> g.getType() == GoalType.SUBGOAL)
                .filter(g -> !g.getId().equals(child.getId()))
                .filter(g -> !g.getId().equals(givenUpParentId))
                .filter(g -> !tree.isDescendantOf(g, givenUpParentId))
                .filter(g -> !tree.isDescendantOf(g, child.getId()))
                .toList();
        if (candidates.isEmpty()) return null;
        return goalAdoptionService.findAdoptiveParent(closing(child), child, candidates)
                .map(GoalEntity::getId)
                .orElse(null);
    }

    // ---- An exhausted goal restructured: its unmet criteria carried into new goals, the goal itself subsumed ----

    /** Role stamped on residue subgoals created by {@link #rescopeResidueSubGoal}. */
    public static final String VERIFICATION_RESIDUE_ROLE = "verification-residue";

    /** Role stamped on per-criterion subgoals created by {@link #divideExhaustedSubGoal}. */
    public static final String DIVIDED_CRITERION_ROLE = "divided-criterion";

    /**
     * T3-BK: Injects one micro-subgoal per unmet criterion as siblings of the graduating subgoal.
     * Each micro-subgoal gets a single-criterion {@code acceptanceCriteria} block so evolution
     * can focus exclusively on that one remaining requirement.
     */
    public Optional<GoalProgressApplicationResult> graduateSubgoal(String graduatingSubGoalId, List<Integer> unmetIndices,
                                                                    List<String> allCriteria) {
        if (unmetIndices == null || unmetIndices.isEmpty() || allCriteria == null) return Optional.empty();
        GoalEntity graduating = tree.goals.get(graduatingSubGoalId);
        if (graduating == null || graduating.getStatus() != GoalStatus.ACTIVE) return Optional.empty();
        String parentId = graduating.getParentId() != null ? graduating.getParentId() : tree.rootId;

        List<String> followUp = new ArrayList<>();
        for (int idx : new LinkedHashSet<>(unmetIndices)) {
            if (idx < 1 || idx > allCriteria.size()) continue;
            String criterionText = allCriteria.get(idx - 1);
            String microGoalId = "micro-" + java.util.UUID.randomUUID();
            String description = "Satisfy remaining criterion: " + criterionText;
            commands.addSubGoal(microGoalId, description, false, parentId, "graduation", null);
            commands.setAcceptanceCriteria(microGoalId, List.of(criterionText), graduating);
            followUp.add(microGoalId);
        }
        if (followUp.isEmpty()) return Optional.empty();
        return Optional.of(commands.transitionToSubsumed(graduating, "Remaining criteria transferred to graduation follow-ups",
                SubsumptionReason.COVERED, GoalDisposition.GRADUATED, followUp));
    }

    /**
     * T4-BP consumer #4 (2026-06-12): residue re-scope on partial verification. The exhaustion
     * rescue's verification pass produces an exact diagnosis — which criteria hold, which don't —
     * and previously the loop only banked it: the subgoal still went GIVEN_UP and its unmet
     * criteria blocked root closure via the T2-DR ledger (observed 14:45 run: root GIVEN_UP over
     * one subgoal whose unmet residue was "return 404 when book/member missing" — a diagnosis the
     * verifier had already made). Every other diagnosed failure class becomes a work item
     * (compile error → BUILD_FIX, coverage gap → injectCoverageGaps, packaging failure → T4-AN-8);
     * this gives the verification diagnosis the same path.
     *
     * <p>Creates one follow-up subgoal under the exhausted goal's parent carrying exactly the
     * unmet criteria, and transitions the exhausted goal to SUBSUMED/COVERED naming it (banked
     * criteria stay banked; SUBSUMED passes the closure ledger). Bounds: residue goals are never
     * re-scoped themselves (one generation), and a residue description matching a GIVEN_UP goal
     * is not re-proposed (T1-DE dedup). Empty result = caller proceeds with the normal give-up.
     */
    public Optional<String> rescopeResidueSubGoal(String exhaustedGoalId, List<String> unmetCriteria) {
        if (exhaustedGoalId == null || unmetCriteria == null || unmetCriteria.isEmpty()) return Optional.empty();
        GoalEntity g = tree.goals.get(exhaustedGoalId);
        if (g == null) return Optional.empty();
        if (VERIFICATION_RESIDUE_ROLE.equals(g.getRole())) {
            log.info("rescopeResidueSubGoal: {} is already a residue goal — one generation only, proceeding with give-up", exhaustedGoalId);
            return Optional.empty();
        }
        String residueDescription = GoalRescope.residueDescription(g.getDescription());
        if (goalSimilarityService != null
                && goalSimilarityService.countGivenUpMatches(residueDescription) >= GoalSimilarityService.GIVEN_UP_RETRY_LIMIT) {
            log.info("rescopeResidueSubGoal: residue for {} already failed as GIVEN_UP — proceeding with give-up", exhaustedGoalId);
            return Optional.empty();
        }
        String id = "goal-" + UUID.randomUUID();
        String parentId = g.getParentId() != null ? g.getParentId() : tree.rootId;
        commands.addSubGoal(id, residueDescription, true, parentId, VERIFICATION_RESIDUE_ROLE,
                GoalKind.EXECUTABLE);
        commands.setAcceptanceCriteria(id, unmetCriteria, g);
        // Delegated, not merely subsumed: the journal links the original to the goal that now carries its criteria.
        commands.transitionToSubsumed(g, "unmet verified criteria re-scoped into " + id, SubsumptionReason.COVERED,
                GoalDisposition.DELEGATED, List.of(id));
        log.info("T4-BP-4: re-scoped {} unmet criteria of {} into residue subgoal {} (original SUBSUMED)",
                unmetCriteria.size(), exhaustedGoalId, id);
        return Optional.of(id);
    }

    /**
     * T2-EJ: divide an exhausted subgoal's unmet criteria into per-criterion subgoals. The
     * 2026-06-27 reliability batch's one genuine failure was a REQUIRED subgoal ("Implement POST
     * /loans endpoint") bundling five behaviour rules as one block — the model satisfied none of
     * the five across four retries, so it went GIVEN_UP and doomed the root. Finer per-rule
     * subgoals are independently attemptable and their progress is bankable; this extends the
     * T4-BP-4 residue path (some-pass) to the 0-pass-but-divisible case.
     *
     * <p>Bounds: needs at least two DISTINCT unmet criteria (a single criterion has nothing to
     * split), one division level only (divided/residue goals are never divided again), and a
     * child description matching a GIVEN_UP goal is not re-proposed (T1-DE dedup). Children
     * inherit the exhausted goal's REQUIRED/EXTRA origin explicitly — {@code addSubGoal}'s
     * origin rule would stamp them EXTRA (injected role), and the slice-1a closure would then
     * absorb their failures, letting the root complete with the divided behaviour still missing.
     * Empty result = caller proceeds with the normal give-up.
     */
    public List<String> divideExhaustedSubGoal(String exhaustedGoalId, List<String> unmetCriteria) {
        if (exhaustedGoalId == null || unmetCriteria == null) return List.of();
        GoalEntity g = tree.goals.get(exhaustedGoalId);
        if (g == null) return List.of();
        if (DIVIDED_CRITERION_ROLE.equals(g.getRole()) || VERIFICATION_RESIDUE_ROLE.equals(g.getRole())) {
            log.info("divideExhaustedSubGoal: {} has role {} — one division level only, proceeding with give-up",
                    exhaustedGoalId, g.getRole());
            return List.of();
        }
        List<String> distinct = GoalRescope.criteriaToDivide(unmetCriteria);
        if (distinct.isEmpty()) return List.of();

        String parentId = g.getParentId() != null ? g.getParentId() : tree.rootId;
        List<String> childIds = new ArrayList<>();
        for (String criterion : distinct) {
            String description = GoalRescope.dividedDescription(g.getDescription(), criterion);
            if (goalSimilarityService != null
                    && goalSimilarityService.countGivenUpMatches(description) >= GoalSimilarityService.GIVEN_UP_RETRY_LIMIT) {
                log.info("divideExhaustedSubGoal: criterion already failed as GIVEN_UP, not re-proposing: {}", criterion);
                continue;
            }
            String id = "goal-" + UUID.randomUUID();
            commands.addSubGoal(id, description, childIds.isEmpty(), parentId, DIVIDED_CRITERION_ROLE,
                    GoalKind.EXECUTABLE);
            commands.setAcceptanceCriteria(id, List.of(criterion), g);
            childIds.add(id);
        }
        if (childIds.isEmpty()) {
            log.info("divideExhaustedSubGoal: no criterion of {} survived the dedup guard — proceeding with give-up",
                    exhaustedGoalId);
            return List.of();
        }
        commands.transitionToSubsumed(g, "unmet criteria divided into per-criterion subgoals " + childIds,
                SubsumptionReason.COVERED, GoalDisposition.DELEGATED, childIds);
        log.info("T2-EJ: divided {} unmet criteria of {} into {} per-criterion subgoals {} (original SUBSUMED)",
                distinct.size(), exhaustedGoalId, childIds.size(), childIds);
        return childIds;
    }

    /** T6-U: why the root cannot close in this run, when the only thing left is a line no kept test answers. */
    public Optional<String> unanswerableAtClosure() {
        return Optional.ofNullable(tree.unanswerableAtClosure);
    }

    /**
     * T1-DD tertiary: warns for every COMPLETED goal that still has an ACTIVE child (the completion guard prevents new
     * ones; this surfaces a path that bypasses it); how many there are -- 0 in a healthy tree.
     */
    public int assertGoalTreeIntegrity() {
        int violations = 0;
        for (GoalEntity g : tree.goals.values()) {
            if (g.getStatus() != GoalStatus.COMPLETED) continue;
            long activeChildren = tree.getSubGoals(g.getId()).stream().filter(c -> c.getStatus() == GoalStatus.ACTIVE).count();
            if (activeChildren > 0) {
                log.warn("T1-DD: tree integrity violation goalId={} status=COMPLETED activeChildren={}", g.getId(), activeChildren);
                if (commands.behaviourLogger != null) {
                    String cycleId = tree.cycleContext != null ? tree.cycleContext.cycleName() : "unknown";
                    commands.behaviourLogger.guardViolated(cycleId, "T1-DD",
                            "tree integrity violation: goalId=" + g.getId() + " COMPLETED with " + activeChildren + " ACTIVE children");
                }
                violations++;
            }
        }
        return violations;
    }
}
