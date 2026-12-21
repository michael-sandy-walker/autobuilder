package com.walpro.autobuilder.goal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * Turns a gap something observed into work: a closure gate's refusal, the coverage review, a behavioural defect seen
 * mid-run, a missing entry point, a refuted closure claim. Drops paraphrases of given-up work, reopens a given-up gate
 * item under the gate's current observation, reopens a completion the gap contradicts, creates the rest as first-wave
 * work, and counts what changed the tree for the stall brake. It reads the goal tree and writes through the goal commands.
 */
@org.springframework.stereotype.Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the work items this session put through the closure edge, counted for the stall brake")
public class WorkItemIntake {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(WorkItemIntake.class);

    /** The test gate's work item, followed by the gate's blocker as it was when the item was made. */
    public static final String TEST_SUITE_WORK_ITEM = "[BUILD_FIX] Make the project's own test suite pass — ";

    private final GoalTree tree;
    private final GoalCommands commands;
    private final com.walpro.autobuilder.graph.goal.GoalGraphService goalGraphService;

    /** T1-DE: similarity dedup for coverage-review; optional. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    GoalSimilarityService goalSimilarityService;

    /** Coverage retrospective; optional, absent in tests that do not need it. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService coverageRetrospectiveService;

    /** T2-EI (D2): the deterministic endpoint-surface query; optional. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.structure.EndpointSurfaceQuery endpointSurfaceQuery;

    public WorkItemIntake(GoalTree tree, GoalCommands commands,
                          com.walpro.autobuilder.graph.goal.GoalGraphService goalGraphService) {
        this.tree = tree;
        this.commands = commands;
        this.goalGraphService = goalGraphService;
    }

    /**
     * Manual coverage review — called via REST, not automatically.
     * Compares the root goal description against all terminal subgoals and injects any
     * missing features as new first-wave subgoals (planningRunId=0).
     * If gaps are found and root is COMPLETED/GIVEN_UP, resets it to ACTIVE so the loop
     * can resume. Emits REPLAN_REQUESTED to kick the planner.
     * <p>
     * T1-DE: proposals that paraphrase already-GIVEN_UP goals are dropped via similarity
     * dedup, and calls are rate-limited by a per-session merge-gated budget.
     *
     * @return result with injected features, dropped count, and budgetExceeded flag
     */
    public CoverageReviewResult triggerManualCoverageReview() {
        GoalEntity root = tree.rootGoalEntity();
        if (root == null) {
            log.warn("coverage-review: no root goal defined — nothing to review");
            return new CoverageReviewResult(List.of(), 0);
        }
        if (coverageRetrospectiveService == null) {
            log.warn("coverage-review: CoverageRetrospectiveService not wired — cannot run");
            return new CoverageReviewResult(List.of(), 0);
        }

        List<String> missing = coverageRetrospectiveService.findMissingFeatures(
                commands.purpose().specification(), tree.getAllGoals());

        if (missing.isEmpty()) {
            log.info("coverage-review: no gaps found — root goal appears fully covered");
            return new CoverageReviewResult(List.of(), 0);
        }

        return injectCoverageGaps(root, missing);
    }

    /**
     * T4-I: total work items ever injected through the closure edge this session. Monotonic;
     * read by {@code RootConvergenceTracker} as a progress class — a closure-gate injection is
     * measured distance-to-done materializing as fresh required work, which the planner cannot
     * fake and the brake must not read as stall (run 1 of 2026-07-03 was paused 34 seconds
     * after the package gate injected the entry-point work item, before a single attempt).
     */
    int closureEdgeInjections = 0;

    /** See {@link #closureEdgeInjections}. */
    public int countClosureEdgeInjections() {
        return closureEdgeInjections;
    }

    /** A first reopen made by root closure's blocker recovery counts for the brake like one made here. */
    void countClosureEdgeReopen() {
        closureEdgeInjections++;
    }

    /**
     * T4-CY: raises a behavioural defect the running artifact was observed to have, mid-run.
     *
     * <p>Distinct from every other injection path in that it does not come from a gate REFUSING
     * completion — it comes from the loop looking at its own output while it still has budget to
     * act. Returns true when the item landed; a paraphrase of abandoned work is dropped by the
     * usual guard, which is why this defers to {@link #injectCoverageGaps} rather than writing a
     * goal directly.
     */
    public boolean injectObservedBehaviouralDefect(String description) {
        return injectObservedBehaviouralDefect(description, List.of());
    }

    /**
     * T4-DW: as above, recording WHICH criteria the observation refuted.
     *
     * <p>A defect the probes attributed to named criteria is a claim about those criteria, and is
     * answered by probing them again — not by a later run happening not to contradict anything.
     * With nothing attributed the item is the whole-artifact claim the gate's summary describes,
     * and the serving observation answers it.
     */
    public boolean injectObservedBehaviouralDefect(String description, List<String> refutedCriteria) {
        return injectObservedBehaviouralDefect(description, refutedCriteria, null);
    }

    /**
     * T4-DW: as above, with the claim the gate named for this defect. {@code null} keeps the
     * default, where attribution alone chooses between {@code CLAIM_CRITERION} and
     * {@code CLAIM_SERVES}; a named claim (the archive's missing entry point) is stamped as given
     * so the evidence that retires the item is the evidence about that claim.
     */
    public boolean injectObservedBehaviouralDefect(String description, List<String> refutedCriteria,
                                                   String claim) {
        GoalEntity root = tree.rootGoalEntity();
        if (root == null || description == null || description.isBlank()) return false;
        CoverageReviewResult injected = injectCoverageGaps(root, List.of(description), true);
        if (injected.injected().isEmpty()) return false;
        boolean attributed = refutedCriteria != null && !refutedCriteria.isEmpty();
        for (String id : injected.injectedIds()) {
            commands.updateWorkItem(id, item -> item.withOriginatingGate(com.walpro.autobuilder.run.build.BlockerTypes.GATE_BOOT));
            commands.updateWorkItem(id, item -> item.withClaim(claim != null ? claim
                    : attributed ? com.walpro.autobuilder.run.build.BlockerTypes.CLAIM_CRITERION
                               : com.walpro.autobuilder.run.build.BlockerTypes.CLAIM_SERVES));
            if (attributed) {
                commands.updateWorkItem(id, item -> item.withClaimedCriteria(refutedCriteria));
            }
        }
        log.warn("T4-CY: observed behavioural defect injected as work: {}", description);
        return true;
    }

    /**
     * T4-CZ: requires an application entry point NOW, rather than when closure is attempted.
     *
     * <p>The requirement itself is T4-CV's and unchanged — same work-item text, same acceptance
     * criterion, same injection path (so the paraphrase guard and per-gap idempotency apply). Only
     * its TIMING changes, because the closure edge turned out to be unreachable for the runs that
     * need it most: seven of seven {@code artifact-build-failed} runs died on
     * {@code Unable to find main class}, five of them consecutively, each with no entry point
     * anywhere and each having never emptied its backlog, so T4-CV never ran.
     *
     * <p><b>Why this is not the packaging check that was reverted.</b> That one asked whether the
     * whole tree could be PACKAGED on every merge — a whole-project property demanded of a partial
     * skeleton, which stalled runs and was correctly moved to the halt edge. This asks only whether
     * an entry point EXISTS, which is scaffolding rather than an end-stage property, and it reads the
     * files already in memory: no build, no boot, nothing to be mid-repair about.
     *
     * <p>Returns true when the requirement landed. Silent and false when the specification does not
     * call for a runnable artifact — a library goal is entitled to have no entry point.
     */
    public boolean requireEntryPointNow(Map<String, String> outputFiles) {
        GoalEntity root = tree.rootGoalEntity();
        if (root == null || commands.purpose().specification() == null) return false;
        if (outputFiles == null || outputFiles.isEmpty()) return false;
        if (endpointSurfaceQuery == null
                || !endpointSurfaceQuery.specRequiresRunnableArtifact(commands.purpose().specification())) {
            return false;
        }
        if (com.walpro.autobuilder.build.EntryPointScan
                .hasJavaEntryPointInSources(outputFiles)) {
            return false;
        }
        CoverageReviewResult injected = injectCoverageGaps(root, List.of(
                com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM), true);
        if (injected.injected().isEmpty()) return false;
        for (String id : injected.injectedIds()) {
            commands.setAcceptanceCriteria(id, List.of(
                    com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION));
            commands.updateWorkItem(id, item -> item.withOriginatingGate(com.walpro.autobuilder.run.build.BlockerTypes.GATE_BOOT));
            // T4-DW: a claim about the SOURCES, so the scan that raised it is the evidence that
            // retires it — no launch required, which matters because this item lives in runs whose
            // tree does not compile.
            commands.updateWorkItem(id, item -> item.withClaim(com.walpro.autobuilder.run.build.BlockerTypes.CLAIM_ENTRY_POINT));
        }
        log.warn("T4-CZ: the specification names endpoints and no source declares an entry point —"
                + " requirement injected mid-run rather than waiting for a closure attempt");
        return true;
    }

    /**
     * Shared injection path for coverage gaps — used by the manual REST review above and by the
     * {@link #autoCompleteRootIfSatisfied()} coverage gate. Filters GIVEN_UP paraphrases (T1-DE),
     * reactivates a terminal root, injects survivors as first-wave subgoals, and raises
     * {@code REPLAN_REQUESTED}.
     */
    CoverageReviewResult injectCoverageGaps(GoalEntity root, List<String> missing) {
        return injectCoverageGaps(root, missing, false);
    }

    /**
     * @param gateObservation true when {@code missing} is a deterministic closure gate's own
     *        observation of the artifact. T4-CQ: such an item, once GIVEN_UP, used to be dropped
     *        here as a "paraphrase" of itself every time the gate saw the defect again -- 145 and
     *        148 times in two adopted runs, which then sat to the deadline with the one piece of
     *        work that could satisfy the gate unreachable. A gate's re-observation is a fact about
     *        the artifact, not a re-proposal: the given-up item is REOPENED carrying the current
     *        observation. Bounded by the convergence brake, which counts only a goal's first reopen
     *        as progress, and by the closure memo, which does not re-judge an unchanged tree.
     */
    CoverageReviewResult injectCoverageGaps(GoalEntity root, List<String> missing, boolean gateObservation) {
        Screened screened = screenGivenUp(missing, gateObservation);
        List<String> toInject = screened.toInject();
        int dropped = screened.dropped();
        List<String> revivedIds = screened.revivedIds();

        if (toInject.isEmpty() && !revivedIds.isEmpty()) {
            commands.persist();
            closureEdgeInjections += screened.revivedFirstTime();
            requestReplanForCoverage();
            return new CoverageReviewResult(List.copyOf(revivedIds), dropped, List.copyOf(revivedIds));
        }
        if (toInject.isEmpty()) {
            log.info("coverage-review: all {} LLM proposals dropped as GIVEN_UP paraphrases — no injection", missing.size());
            return new CoverageReviewResult(List.of(), dropped);
        }

        // T1-FG: closure-edge injection is idempotent per gap. Run 7 (2026-07-03) minted 15 twins
        // of the same D2 endpoint item — 4 promoted COMPLETED by score-based closure while the
        // endpoint provably did not exist, 10 SUBSUMED as near-duplicates — and halted on an
        // "empty" backlog. A gap re-detected at the closure edge is a deterministic observation that a
        // recorded completion of the same work is FALSE: reopen the twin instead of injecting a
        // copy; an ACTIVE twin means the work is already queued. Exact-normalized match only —
        // the items are template-generated, and fuzzy matching would merge genuinely distinct
        // endpoints one token apart (POST /loans vs POST /loans/{}/return).
        List<String> toCreate = new ArrayList<>();
        List<String> blocking = new ArrayList<>(revivedIds);
        List<String> liveIds = new ArrayList<>(revivedIds);
        int reopened = revivedIds.size();
        int alreadyQueued = 0;
        int reopenBrakeObservations = screened.revivedFirstTime();
        for (String desc : toInject) {
            GoalEntity twin = findExactSubgoalTwin(desc);
            switch (GapTwin.of(twin)) {
                case NONE -> {
                    toCreate.add(desc);
                    blocking.add(desc);
                }
                case QUEUED -> {
                    alreadyQueued++;
                    blocking.add(desc);
                }
                case EXHAUSTED -> dropped++;
                case LET_GO -> {
                    // T4-EC: let go with the objective met -- its completion is not contradicted by the same refusal again.
                    dropped++;
                    log.info("coverage-review: [{}] was let go with the objective met -- not reopened: {}", twin.getId(), desc);
                }
                case CONTRADICTED -> {
                    int reopens = reopenContradictedCompletion(twin, desc);
                    reopened++;
                    // Only the FIRST reopen of a goal is convergence-brake observation: a repeat reopen
                    // means promote-falsely/reopen cycling, and counting it would let the oscillation
                    // reset the brake forever.
                    if (reopens == 1) reopenBrakeObservations++;
                    liveIds.add(twin.getId());
                    blocking.add(desc);
                }
            }
        }
        if (blocking.isEmpty()) {
            log.info("coverage-review: all {} gap(s) map to exhausted twins — no injection", toInject.size());
            return new CoverageReviewResult(List.of(), dropped);
        }

        log.warn("coverage-review: {} missing feature(s) — {} injected, {} reopened, {} already queued ({} dropped as paraphrases/exhausted)",
                blocking.size(), toCreate.size(), reopened, alreadyQueued, dropped);

        reopenRootForCoverageWork(root);

        if (!toCreate.isEmpty()) {
            liveIds.addAll(commands.createFirstWaveWork(toCreate));
        } else if (reopened > 0) {
            commands.persist();
        }

        requestReplanForCoverage();

        // Brake observations: creations and first reopens change the tree; an already-queued twin or
        // a repeat reopen does not (counting them would reset the convergence brake forever).
        closureEdgeInjections += toCreate.size() + reopenBrakeObservations;
        return new CoverageReviewResult(blocking, dropped, liveIds);
    }

    /**
     * What the given-up filter leaves of a set of gaps.
     *
     * @param toInject         the gaps still to place
     * @param dropped          paraphrases of given-up work, dropped
     * @param revivedIds       given-up gate items reopened under the gate's current observation
     * @param revivedFirstTime how many of those were reopened for the first time (brake observations)
     */
    private record Screened(List<String> toInject, int dropped, List<String> revivedIds, int revivedFirstTime) {}

    /**
     * T1-DE: drops gaps that paraphrase given-up work too often. T4-CQ: a gate's own observation instead reopens the
     * given-up item it raised for the same defect.
     */
    private Screened screenGivenUp(List<String> missing, boolean gateObservation) {
        if (goalSimilarityService == null) return new Screened(missing, 0, List.of(), 0);
        List<String> filtered = new ArrayList<>();
        List<String> revivedIds = new ArrayList<>();
        int dropped = 0;
        int revivedFirstTime = 0;
        for (String desc : missing) {
            GoalEntity givenUpTwin = gateObservation ? findGivenUpGateTwin(desc) : null;
            if (givenUpTwin != null) {
                if (reopenForGateObservation(givenUpTwin, desc) == 1) revivedFirstTime++;
                revivedIds.add(givenUpTwin.getId());
                continue;
            }
            long givenUpMatches = goalSimilarityService.countGivenUpMatches(desc);
            if (givenUpMatches >= GoalSimilarityService.GIVEN_UP_RETRY_LIMIT) {
                log.warn("T1-DE: dropping coverage-review proposal '{}' — already GIVEN_UP {} time(s) (limit={})",
                        desc, givenUpMatches, GoalSimilarityService.GIVEN_UP_RETRY_LIMIT);
                dropped++;
            } else {
                filtered.add(desc);
            }
        }
        return new Screened(filtered, dropped, revivedIds, revivedFirstTime);
    }

    /** What a gap's exact twin (T1-FG) means for it. */
    enum GapTwin {
        /** No twin: the gap becomes a new item. */
        NONE,
        /** An ACTIVE twin: the work is already queued. */
        QUEUED,
        /** A GIVEN_UP twin: exhausted, the gap is dropped. */
        EXHAUSTED,
        /** A twin let go with the objective met (T4-EC): its completion stands, the gap is dropped. */
        LET_GO,
        /** A COMPLETED or SUBSUMED twin: the re-detected gap contradicts that completion, which reopens. */
        CONTRADICTED;

        static GapTwin of(GoalEntity twin) {
            if (twin == null) return NONE;
            if (twin.getStatus() == GoalStatus.ACTIVE) return QUEUED;
            if (twin.getStatus() == GoalStatus.GIVEN_UP) return EXHAUSTED;
            if (twin.getPlanning().letGoWithObjectiveMet()) return LET_GO;
            return CONTRADICTED;
        }
    }

    /** Reopens a completion the re-detected gap contradicts; returns its reopen count. */
    private int reopenContradictedCompletion(GoalEntity twin, String desc) {
        commands.recordGoalDisposition(twin, GoalDisposition.REOPENED, List.of(), desc);
        // The banked pass-map is part of the contradicted completion — without clearing
        // it, T3-BL's "all criteria banked" early exit re-promotes the reopened goal the
        // next cycle with zero work, and the edge oscillates (run 9, 2026-07-04: 262
        // reopens of one goal at ~4/min). Reopened work must earn its promotion again.
        CriteriaLedger.forget(twin);
        Object prior = twin.getMetadata().get(GoalWorkingState.CLOSURE_EDGE_REOPENS);
        int reopens = prior instanceof Number n ? n.intValue() + 1 : 1;
        twin.getMetadata().put(GoalWorkingState.CLOSURE_EDGE_REOPENS, reopens);
        log.warn("coverage-review: gap contradicts recorded completion — reopening [{}] (reopen #{}) instead of injecting a twin: {}",
                twin.getId(), reopens, desc);
        try {
            goalGraphService.save(twin);
        } catch (Exception e) {
            log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", twin.getId(), e.getMessage());
        }
        return reopens;
    }

    /** Reactivates a terminal root so the loop can work the gaps. */
    private void reopenRootForCoverageWork(GoalEntity root) {
        if (root.getStatus() != GoalStatus.COMPLETED && root.getStatus() != GoalStatus.GIVEN_UP) return;
        commands.recordGoalDisposition(root, GoalDisposition.REOPENED, List.of(), "Coverage review found remaining work");
        log.info("coverage-review: root goal reset to ACTIVE to allow new subgoals to be worked on");
    }

    /** A GIVEN_UP item a closure gate raised whose description the new observation matches. */
    private GoalEntity findGivenUpGateTwin(String description) {
        GoalEntity best = null;
        float bestScore = 0f;
        for (GoalEntity g : tree.goals.values()) {
            if (g.getType() != GoalType.SUBGOAL || g.getStatus() != GoalStatus.GIVEN_UP
                    || !GoalTree.raisedByClosureGate(g)) continue;
            float score = goalSimilarityService.similarity(description, g.getDescription());
            if (score >= GoalSimilarityService.GIVEN_UP_REVIVAL_SIMILARITY && score > bestScore) {
                best = g;
                bestScore = score;
            }
        }
        return best;
    }

    /** Reopens a given-up gate item under the gate's current observation; returns its reopen count. */
    private int reopenForGateObservation(GoalEntity g, String observation) {
        commands.recordGoalDisposition(g, GoalDisposition.REOPENED, List.of(), observation);
        commands.redefine(List.of(GoalCommands.Redefinition.of(g).wording(observation)));
        CriteriaLedger.forget(g);
        g.getMetadata().remove(GoalWorkingState.STAGNATING_CYCLES);
        Object prior = g.getMetadata().get(GoalWorkingState.CLOSURE_EDGE_REOPENS);
        int reopens = prior instanceof Number n ? n.intValue() + 1 : 1;
        g.getMetadata().put(GoalWorkingState.CLOSURE_EDGE_REOPENS, reopens);
        log.warn("T4-CQ: the gate still observes the defect a given-up item was raised for — reopening [{}]"
                + " (reopen #{}) under the current observation: {}", g.getId(), reopens, observation);
        try {
            goalGraphService.save(g);
        } catch (Exception e) {
            log.debug("Neo4j reopen update failed for goal {} (ignoring): {}", g.getId(), e.getMessage());
        }
        return reopens;
    }

    /**
     * T1-FG: exact-normalized-description twin lookup among subgoals (whitespace-insensitive).
     * When several twins exist (run 7 left 15), an ACTIVE one wins — the work is already queued
     * and reopening a dead sibling would create a second live copy.
     */
    GoalEntity findExactSubgoalTwin(String description) {
        if (description == null) return null;
        String needle = description.trim().replaceAll("\\s+", " ");
        if (needle.isEmpty()) return null;
        GoalEntity best = null;
        for (GoalEntity g : tree.goals.values()) {
            if (g.getType() != GoalType.SUBGOAL || g.getDescription() == null) continue;
            if (!needle.equals(g.getDescription().trim().replaceAll("\\s+", " "))) continue;
            if (g.getStatus() == GoalStatus.ACTIVE) return g;
            if (best == null || best.getStatus() == GoalStatus.GIVEN_UP) best = g;
        }
        return best;
    }

    private void requestReplanForCoverage() {
        if (tree.cycleContext != null) {
            tree.cycleContext = tree.cycleContext.issueRequest(
                    com.walpro.autobuilder.run.ChannelRequest.of(
                            com.walpro.autobuilder.run.BasicSignals.REPLAN_REQUESTED, 1.0, "coverage-retro",
                            com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
        }
    }
}
