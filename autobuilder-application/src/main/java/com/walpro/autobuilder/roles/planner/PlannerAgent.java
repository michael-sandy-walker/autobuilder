package com.walpro.autobuilder.roles.planner;

import com.walpro.autobuilder.platform.CheckpointableState;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;

import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.run.ExecutionAgent;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.SignalType;
import com.walpro.autobuilder.goal.AttemptIds;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.SubgoalAdoption;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.AbandonedGoalCluster;
import com.walpro.autobuilder.goal.AbandonedGoalQueryService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.walpro.autobuilder.agent.planner.PlannerHost;
@Slf4j
@Component
@RequiredArgsConstructor
@StateHolder(value = StateBucket.CAPTURE,
        note = "the consecutive empty-backlog injection count is the planner's own brake")
public class PlannerAgent implements ExecutionAgent, CheckpointableState {

    // throttle the planner when the active backlog exceeds this count.
    // Keeps the remaining-goal count bounded and prevents REPLAN_REQUESTED
    // (emitted on every STAGNATING cycle) from flooding the backlog.
    private static final int MAX_ACTIVE_SUBGOALS_BEFORE_THROTTLE = 8;

    // T2-CB: maximum consecutive empty-backlog injections permitted while the stagnation circuit
    // breaker is active without an intervening merge. After this limit the loop halts rather than
    // churning through more injection→exhaust→empty-backlog→bypass cycles.
    private static final int EMPTY_BACKLOG_INJECTION_LIMIT = 3;

    // T2-CB: tracks how many consecutive times the backlog was empty AND the stagnation circuit
    // breaker was active when the planner injected new goals. Reset on any merged cycle or when
    // the circuit breaker is no longer active.
    private int consecutiveEmptyBacklogInjectionsWithoutMerge = 0;

    // T4-DQ: the planner's own brake — how many consecutive empty-backlog injections have
    // happened without a merge. Restored with the rest so a rewound run does not carry a brake
    // earned on cycles it no longer has.
    public record Snapshot(int consecutiveEmptyBacklogInjectionsWithoutMerge) {}

    @Override
    public String stateKey() {
        return "plannerEmptyBacklogBrake";
    }

    @Override
    public Object captureState() {
        return new Snapshot(consecutiveEmptyBacklogInjectionsWithoutMerge);
    }

    @Override
    public void restoreState(com.fasterxml.jackson.databind.JsonNode state,
                             com.fasterxml.jackson.databind.ObjectMapper mapper) {
        consecutiveEmptyBacklogInjectionsWithoutMerge = state == null || state.isNull()
                ? 0
                : mapper.convertValue(state, Snapshot.class).consecutiveEmptyBacklogInjectionsWithoutMerge();
    }

    private final PlannerHost plannerHost;
    private final GoalPlannerService goalPlannerService;
    private final com.walpro.autobuilder.goal.purpose.PurposeService purposeService;
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands;
    private final com.walpro.autobuilder.goal.GoalProgression goalProgression;
    private final SubgoalAdoption subgoalAdoption;
    private final SymbolGroundingService groundingService;
    private final AbandonedGoalQueryService abandonedGoalQueryService;

    // T5-I: optional so unit tests constructing the agent directly need no logger stub.
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.platform.behaviour.BehaviourLogger behaviourLogger;

    @PostConstruct
    public void registerPlanningCallback() {
        goalProgression.setPlanningCallback(this::planInto);
    }

    @Override
    public CycleContextData execute(CycleContextData context) {
        // T1-HR: a replan this run triggers (planInto, through goal promotion) renders the planner service's view of the
        // cycle; give it the context the agents have produced so far, not the one the cycle began with.
        goalPlannerService.setCurrentCycleContext(context);
        log.info("Executing agent (role={})", role());

        // T2-CB: a successful merge means the loop is healthy — reset the empty-backlog churn counter.
        if (context.merged()) {
            consecutiveEmptyBacklogInjectionsWithoutMerge = 0;
        }

        context = ensureFallbackGoalState(context);

        if (DerivedFacts.scopeOutOfScope(context)) {
            String best = context.bestMatchSubGoalId();
            if (best != null && !best.isBlank()) {
                boolean switched = false;
                try {
                    switched = goalCommands.activateSubGoal(best, "planner: scope repair");
                } catch (Exception e) {
                    log.warn("Planner scope repair activation failed (bestMatch={}): {}", best, e.getMessage());
                }

                if (switched) {
                    GoalView g = goalPlannerService.getCurrentSubGoal();
                    context = context
                            .withCurrentSubGoalId(g != null ? g.getId() : best)
                            .withCurrentSubGoalDescription(g != null ? g.getDescription() : context.currentSubGoalDescription());
                } else {
                    log.warn("Planner scope repair could not activate bestMatchSubGoalId={}", best);
                }
            }

            // Consume scope assessment regardless (avoid stale carryover); the guard re-derives
            // the result next cycle if still needed. Bridge hygiene: consume a REST-injected
            // stored entry too.
            context = context
                    .withScopeGuardResult(null)
                    .withBestMatchSubGoalId(null);
        }

        PlannerOutcome rawOutcome = plannerHost.plan(context);
        // T2-DC: rewrite hallucinated paths/symbols before they propagate into goal injection.
        Grounded grounded = applyGrounding(rawOutcome);
        PlannerOutcome outcome = grounded.outcome();
        for (String sym : grounded.undefinedSymbols()) {
            context = context.issueRequest(ChannelRequest.of(BasicSignals.MISSING_SYMBOL, 1.0, "planner-grounding:" + sym, ChannelRequest.horizonFromDecay(1.0, 0.25)));
        }

        boolean replanOverride = context.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 1.0);
        if (context.hasOpenRequest(BasicSignals.PLANNING_THROTTLED) && !replanOverride) {
            CycleContextData refreshed = refreshGoalState(context)
                    .withPlannerOutcome(outcome)
                    .withLastPlannerOutcome(outcome);

            // record planner attempt/outcome, but do not inject goals TODO: still to test if this holds
            plannerHost.evolveGraph(refreshed, outcome);
            return refreshed;
        }
        // A REPLAN_REQUESTED override bypasses the throttle for this cycle only —
        // PLANNING_THROTTLED deliberately stays set so subsequent non-replan cycles
        // remain throttled until the signal decays naturally.
        if (replanOverride) {
            context = context.consumeRequest(BasicSignals.REPLAN_REQUESTED);
        }

        // Replan atomicity: suppress root auto-completion while the prune-then-inject
        // sequence is in flight — a transiently empty active set mid-replan must not
        // complete the root (observed 2026-06-08 23:53:26).
        goalProgression.beginPlanning();
        try {
            // remove goals the planner wants to prune before injecting new ones
            // T1-BV: capture subgoal ID before removals so we can detect a mid-cycle subgoal switch
            String subGoalIdBeforeRemovals = context.currentSubGoalId();
            List<String> prunedThisResponse = processRemovals(outcome, context);
            int prunedCount = prunedThisResponse.size();
            GoalView afterRemoval = goalProgression.settleCurrentSubGoal();
            String subGoalIdAfterRemovals = afterRemoval != null ? afterRemoval.getId() : null;
            if (!Objects.equals(subGoalIdBeforeRemovals, subGoalIdAfterRemovals)) {
                log.info("Planner: active subgoal changed [{}] → [{}] after removal — clearing stale SUBGOAL_EXHAUSTED + STAGNATION",
                        subGoalIdBeforeRemovals, subGoalIdAfterRemovals);
                context = context
                        .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                        .consumeRequest(BasicSignals.STAGNATION); // T1-BX: remove STAGNATION
            }

            // only inject new goals when the active backlog is empty.
            // replanOverride is intentionally NOT an exception here: when stagnation or exhaustion
            // fires, AutobuilderService raises REPLAN_REQUESTED, which would bypass the guard and
            // inject new goals on top of already-stagnating ones (observed: remaining 5→8 before crash).
            // The correct replan flow is: bad goals get marked GIVEN_UP by the exhaustion handler,
            // which empties the backlog, and then the next planner cycle injects a fresh plan.
            int remainingCount = goalPlannerService.getRemainingGoals().size();
            boolean backlogEmpty = remainingCount == 0;
            // Structured replan: same response included #SubGoalRemove that pruned ≥1 goal AND
            // #SubGoalAppend with new goals. This is an explicit replacement, not REPLAN_REQUESTED-
            // driven pile-on — the LLM made room before proposing. Bypass the backlog-non-empty guard.
            boolean structuredReplan = !backlogEmpty
                    && prunedCount > 0
                    && outcome.newGoals() != null && !outcome.newGoals().isEmpty();

            SubgoalAdoption.Adoption injection;
            if (context.stagnationCircuitBreakerActive() && !backlogEmpty) {
                // T1-AH: stagnation circuit breaker — planner in prune-only mode.
                // Removals (processRemovals above) still run; new injection is suppressed.
                // Exception: if the backlog is already empty (currentSubGoalId==null), prune-only mode
                // is incoherent — there is nothing to prune, and all other agents are blocked on a
                // missing subgoal. Allow injection so the loop can recover.
                log.warn("Planner: stagnation circuit breaker active — skipping subgoal injection (prune-only mode)");
                injection = NOTHING_ADOPTED;
            } else if (backlogEmpty) {
                // T1-CP: nest replacement subgoals under the GIVEN_UP subgoal rather than injecting
                // at root. Injecting at root (T1-CA) inflated the root's direct-child denominator,
                // making the completion ratio unreachable when multiple replan rounds occurred
                // (e.g. 6/14 = 43% < 50% threshold instead of 6/8 = 75%).
                String effectiveParentId = context.currentSubGoalId();
                // T1-HQ: T1-CP nests REPLACEMENTS under a dead parent. A current subgoal this response closed as
                // fulfilled ("its criteria hold -- fulfilled instead") is not dead and is not being replaced: new
                // work goes to its own level. Run 2026-12-08_00-23-10 nested the spec's Book endpoints under a
                // fulfilled "investigate risky-deletion" subgoal, which T4-FK then re-opened to hold them.
                GoalView closedCurrent = effectiveParentId == null ? null : goalPlannerService.getGoalById(effectiveParentId);
                if (closedCurrent != null && closedCurrent.getStatus() == GoalStatus.COMPLETED) {
                    log.info("T1-HQ: current subgoal [{}] was fulfilled, not given up -- new subgoals go to its level, not under it",
                            effectiveParentId);
                    effectiveParentId = closedCurrent.getParentId();
                }
                if (effectiveParentId != null && afterRemoval != null
                        && (afterRemoval.getStatus() == GoalStatus.GIVEN_UP
                                || afterRemoval.getStatus() == GoalStatus.SUBSUMED)) {
                    log.info("backlog empty with current subgoal [{}] terminal — injecting replacements under dead parent",
                            subGoalIdAfterRemovals);
                    // T1-CH: clear stale evolution fingerprints so the new subgoals get a clean
                    // evolution slate. Without this the scope guard compares their descriptions
                    // against the dead subgoal's diff → always OUT_OF_SCOPE →
                    // SUBGOAL_SCOPE_MISMATCH → mut=null cascade → immediate GIVEN_UP again.
                    context = context
                            .withLastEvolutionFingerprint(null)
                            .withLastEvaluatedEvolutionFingerprint(null);
                    log.info("cleared evolution fingerprints on replacement injection under GIVEN_UP parent");
                }

                // T2-CB: when the stagnation circuit breaker is active and the backlog is empty,
                // T2-BO's bypass allows injection to prevent deadlock — but if every injection
                // immediately exhausts without a merge, the loop churns indefinitely. Cap it.
                if (context.stagnationCircuitBreakerActive()) {
                    consecutiveEmptyBacklogInjectionsWithoutMerge++;
                    if (consecutiveEmptyBacklogInjectionsWithoutMerge >= EMPTY_BACKLOG_INJECTION_LIMIT) {
                        log.error("T2-CB: {} consecutive empty-backlog injections with stagnation circuit breaker active and no merge — halting to prevent infinite churn.",
                                consecutiveEmptyBacklogInjectionsWithoutMerge);
                        context = context
                                .withGoalExhaustedReason("empty-backlog-injection-limit")
                                .withPausedReason("empty-backlog-injection-limit");
                        return context.withPlannerOutcome(outcome).withLastPlannerOutcome(outcome);
                    }
                    log.warn("Planner: stagnation circuit breaker active but backlog empty — allowing injection ({}/{} before halt)",
                            consecutiveEmptyBacklogInjectionsWithoutMerge, EMPTY_BACKLOG_INJECTION_LIMIT);
                } else {
                    consecutiveEmptyBacklogInjectionsWithoutMerge = 0;
                }

                // inject goals into planner service + similarity registry
                injection = injectOutcomeGoals(outcome, effectiveParentId, grounded.undefinedPerDescription(), context, prunedThisResponse);
            } else if (structuredReplan) {
                log.info("Planner: structured replan (pruned {}, proposing {}) — bypassing backlog-non-empty guard",
                        prunedCount, outcome.newGoals().size());
                injection = injectOutcomeGoals(outcome, null, grounded.undefinedPerDescription(), context, prunedThisResponse);
            } else {
                log.info("Planner: skipping injection — {} active subgoals already in backlog", remainingCount);
                injection = NOTHING_ADOPTED;
            }

            plannerHost.evolveGraph(context, outcome);

            // T1-EI: apply any LLM-driven #SubGoalReactivate before refreshGoalState so the freshly
            // ACTIVE subgoal can be promoted to current.
            context = applyExplicitReactivations(outcome, context);

            context = refreshGoalState(context);
            context = context.withSkippedGoals(injection.skipped().isEmpty() ? null : injection.skipped());
            context = context.withSkippedProposalMatches(
                    injection.proposalMatches().isEmpty() ? null : injection.proposalMatches());

            // T1-EI: surface auto-reactivated ids so downstream agents see them as fresh subgoals.
            if (!injection.reactivatedGoalIds().isEmpty()) {
                log.info("T1-EI: auto-reactivated {} goal(s) this cycle: {}",
                        injection.reactivatedGoalIds().size(), injection.reactivatedGoalIds());
            }

            // If more proposals were rejected (duplicate) than accepted, the planner is spinning —
            // raise PLANNING_THROTTLED so the next cycle deprioritises the planner. This is relative:
            // majority-rejection is the threshold, not a fixed count.
            if (injection.skipped().size() > injection.adopted()) {
                log.warn("Planner skip ratio exceeded majority ({} skipped / {} injected) — raising PLANNING_THROTTLED",
                        injection.skipped().size(), injection.adopted());
                context = context.issueRequest(ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 0.6, "planner-skip-ratio", ChannelRequest.horizonFromDecay(0.6, 0.15)));
            }

            // if the backlog already exceeds the per-call cap, throttle the planner to
            // prevent REPLAN_REQUESTED (raised on every STAGNATING cycle) from piling on more work.
            if (goalPlannerService.getRemainingGoals().size() > MAX_ACTIVE_SUBGOALS_BEFORE_THROTTLE) {
                log.warn("Planner: backlog cap reached ({} active subgoals) — raising PLANNING_THROTTLED",
                        goalPlannerService.getRemainingGoals().size());
                context = context.issueRequest(ChannelRequest.of(BasicSignals.PLANNING_THROTTLED, 0.9, "goal-backlog-cap", ChannelRequest.horizonFromDecay(0.9, 0.10)));
            }

            return context.withPlannerOutcome(outcome).withLastPlannerOutcome(outcome);
        } finally {
            goalProgression.endPlanning();
        }
    }

    @Override
    public String name() {
        return "planner";
    }

    @Override
    public String role() {
        return "planner";
    }

    @Override
    public java.util.Set<SignalType> getSupportedSignals() {
        return BasicSignals.PLANNER_SIGNALS;
    }

    private CycleContextData ensureFallbackGoalState(CycleContextData context) {
        boolean noCurrent = context.currentGoalId() == null;
        boolean noRemaining = context.remainingGoals() == null || context.remainingGoals().isEmpty();

        if (noCurrent && noRemaining) {
            // The fallback used to name two ids that are never created as goals
            // ("bootstrap-project-structure" / "create-basic-structure"). Whatever treated one as
            // a real parent next threw `Parent goal not found` — the failure AutobuilderService's
            // `awaitingGoal` field documents as how the first adopted run died at boot, and the
            // same wall a cross-lineage rewind hits from the other side (2026-09-14): a restored
            // tree whose goals are all UUIDs left the loop crash-looping here every five seconds,
            // 179 cycles started and nine finished, with no mutation ever proposed.
            //
            // A placeholder is only safe where nothing resolves it. Point at the goal tree that
            // actually exists instead, and where there is none, say so and change nothing —
            // inventing a parent cannot help a run that has no goals to parent under.
            GoalView realRoot = goalPlannerService.getRootGoal();
            if (realRoot != null && realRoot.getId() != null) {
                log.warn("No current or remaining goals found — falling back to the real root goal [{}]",
                        realRoot.getId());
                return context.withCurrentGoalId(realRoot.getId())
                        .withCurrentSubGoalId(null)
                        .withPlannerOutcome(null)
                        .withEvaluationFeedback(context.evaluationFeedback())
                        .withRecommendation(context.recommendation());
            }

            log.error("No current or remaining goals and no root goal in the tree — the planner has "
                    + "nothing to parent under. Leaving the context untouched rather than inventing "
                    + "an id that the next parent lookup would fail on.");
            return context;
        }

        return context;
    }

    /**
     * Callback used by GoalPlannerService to plan under a given parent goal id.
     * Returns the number of subgoals successfully injected (0 if all were blocked by deduplication).
     */
    public int planInto(CycleContextData ctx, String parentGoalId) {
        GoalView parent = goalPlannerService.getGoalById(parentGoalId);
        if (parent == null) {
            log.warn("Cannot plan into null parent: {}", parentGoalId);
            return 0;
        }

        AttemptIds ids = goalCommands.ensureAttemptIdsFor(parent.getId());

        GoalView root = goalPlannerService.getRootGoal();
        String goalId = root != null ? root.getId() : null;
        String goalDescription = purposeService.specification();

        String parentDescription = parent.getDescription();

        CycleContextData base = (ctx != null) ? ctx : CycleContextData.builder().build();

        // Always start from ctx, but overwrite the planning scope fields deterministically
        CycleContextData planningContext = base
                .withCurrentGoalId(goalId)
                .withCurrentGoalDescription(goalDescription)
                .withCurrentSubGoalId(parent.getId())
                .withCurrentSubGoalDescription(parentDescription)
                .withLastAttemptId(ids.attemptId())
                .withParentAttemptId(ids.parentAttemptId())
                .withRemainingGoals(goalPlannerService.getRemainingGoals())
                .withCompletedGoals(goalPlannerService.getCompletedGoals());

        PlannerOutcome rawOutcome = plannerHost.plan(planningContext);
        // T2-DC: ground citations once at the outcome level. Cannot emit MISSING_SYMBOL onto
        // the live cycle context from this callback (planInto returns int, not a context); log
        // undefined symbols so they're visible — execute() will re-emit on the next cycle if
        // the citation persists.
        Grounded grounded = applyGrounding(rawOutcome);
        PlannerOutcome outcome = grounded.outcome();
        if (!grounded.undefinedSymbols().isEmpty()) {
            log.warn("Planner planInto: undefined symbols cited in plan for {}: {}",
                    parentGoalId, grounded.undefinedSymbols());
        }

        // No throttle check here: planInto() is a lifecycle callback, not demand-driven planning.
        // It is only invoked by promoteCurrentSubGoal() when all siblings are exhausted and
        // shouldTriggerPlanner() + plannedOnce already gate it. The PLANNING_THROTTLED signal
        // is stale at this point (set at cycle start, before completions are applied).

        // -1 = planner had nothing to propose (genuine completion signal)
        //  0 = planner proposed goals but all blocked by dedup (T1-BK dedup scenario)
        // >0 = goals injected successfully
        if (!outcome.updated()) {
            log.warn("Planner did not produce new subgoals for {}", parentGoalId);
            plannerHost.evolveGraph(planningContext, outcome);
            return -1;
        }

        var adoption = subgoalAdoption.adopt(proposal(outcome, parentGoalId, grounded.undefinedPerDescription()),
                List.of(), false, ctx != null ? ctx.cycleName() : null);
        if (adoption.considered() == 0) {
            log.warn("Planner produced no non-trivial subgoals for {} after sanitization", parentGoalId);
            plannerHost.evolveGraph(planningContext, outcome);
            return -1;
        }

        plannerHost.evolveGraph(planningContext, outcome);

        // T5-I: one wave applied — tallies for the promotion-time re-plan callback.
        if (behaviourLogger != null) {
            behaviourLogger.planningRun(ctx != null ? ctx.cycleName() : null, parentGoalId,
                    "promotion-replan", adoption.adopted(), adoption.considered() - adoption.adopted(), plannerReason(outcome));
        }

        return adoption.adopted(); // 0 if all proposals were deduped (T1-BK); >0 if some were adopted
    }

    private static SubgoalAdoption.Proposal proposal(PlannerOutcome outcome, String parentGoalId,
                                                     Map<String, Set<String>> undefinedPerDescription) {
        return new SubgoalAdoption.Proposal(parentGoalId, outcome.newGoals(), outcome.goalCriteria(),
                undefinedPerDescription, outcome.planRationale());
    }

    /** T4-EM: the planner's own reason for this wave, for the narrator -- its rationale, else its message. */
    static String plannerReason(PlannerOutcome outcome) {
        if (outcome == null) return null;
        if (outcome.planRationale() != null && !outcome.planRationale().isBlank()) return outcome.planRationale().trim();
        return outcome.message() == null || outcome.message().isBlank() ? null : outcome.message().trim();
    }

    /**
     * T2-DC: result of grounding planner LLM citations against the on-disk output tree.
     *
     * @param undefinedSymbols       all undefined identifiers across the outcome (signal source)
     * @param undefinedPerDescription per proposed-subgoal-description undefined set, keyed by the
     *                                grounded description (what eventually reaches addSubGoal)
     */
    private record Grounded(
            PlannerOutcome outcome,
            Set<String> undefinedSymbols,
            Map<String, Set<String>> undefinedPerDescription) {}

    /**
     * T2-DC: rewrite a {@link PlannerOutcome} so undefined PascalCase identifiers in subgoal
     * descriptions and criteria are annotated {@code [UNDEFINED]}. For each proposed description
     * that cites an undefined symbol, prepend {@code "Create <Name>.java"} to its criteria so the
     * next subgoal is framed as a creation task. The criteria map is rekeyed by the grounded
     * description so downstream lookup-by-description still resolves correctly.
     */
    private Grounded applyGrounding(PlannerOutcome in) {
        if (in == null) return new Grounded(null, Set.of(), Map.of());
        Set<String> undefinedAll = new LinkedHashSet<>();
        Map<String, Set<String>> undefinedPerDesc = new LinkedHashMap<>();

        var grounded = SymbolGroundingService.groundProposedGoals(
                groundingService, in.newGoals(), in.goalCriteria());
        List<String> rewrittenGoals = grounded.goals();
        Map<String, List<String>> rewrittenCriteria = grounded.criteria();
        undefinedAll.addAll(grounded.undefined());
        undefinedPerDesc.putAll(grounded.undefinedPerDescription());

        // No grounding needed — pass the original outcome through unchanged. Preserves object
        // identity for healthy LLM output (no hallucinated symbols, no rewriting) so downstream
        // graph writes / behaviour events see the exact LLM-produced record.
        if (undefinedAll.isEmpty()) {
            return new Grounded(in, Set.of(), Map.of());
        }

        PlannerOutcome rewritten = new PlannerOutcome(
                in.updated(),
                rewrittenGoals,
                in.goalsToRemove(),
                in.message(),
                rewrittenCriteria.isEmpty() ? null : rewrittenCriteria,
                in.planRationale());
        return new Grounded(rewritten, undefinedAll, undefinedPerDesc);
    }

    private List<String> processRemovals(PlannerOutcome outcome, CycleContextData context) {
        List<String> prunedDescriptions = new ArrayList<>();
        if (outcome == null || outcome.goalsToRemove() == null || outcome.goalsToRemove().isEmpty()) {
            return prunedDescriptions;
        }

        int[] pruned = {0};
        for (String entry : outcome.goalsToRemove()) {
            goalPlannerService.getRemainingGoals().stream()
                    .filter(g -> entry.equalsIgnoreCase(g.getId())
                            || (g.getDescription() != null && entry.equalsIgnoreCase(g.getDescription())))
                    .findFirst()
                    .ifPresentOrElse(
                            g -> {
                                // T1-DC: residual guard for unevaluated mutations only.
                                // T1-DA's accepted-but-unmerged guard is no longer needed: EvaluationAgent
                                // now writes mutationState in-cycle and emits ROLE_MERGE on ACCEPTED, so
                                // merge runs before planner can disturb the active subgoal pointer.
                                // The remaining hole is when evolution proposed a mutation this cycle
                                // that has not yet been evaluated — fingerprints diverge in that window.
                                if (g.getId().equals(context.currentSubGoalId())
                                        && context.lastEvolutionFingerprint() != null
                                        && !java.util.Objects.equals(
                                                context.lastEvolutionFingerprint(),
                                                context.lastEvaluatedEvolutionFingerprint())) {
                                    log.warn("T1-DC: refusing to prune subgoal [{}] — evolution this cycle has not been evaluated yet", g.getId());
                                    return;
                                }
                                // A gate's work item is an OBSERVATION, and the planner may not
                                // delete one. Run 2026-09-03_19-05-02: the boot gate watched the
                                // artifact die at startup, injected the exact message as work at
                                // 19:15:23 — and 36 seconds later the planner listed that id under
                                // #SubGoalRemove and replaced it with "implement the complete
                                // BookController". The loop then did exactly that, merging the
                                // controller five times over 25 minutes while the unregistered
                                // repository that actually stopped it was never touched again. The
                                // run shipped an artifact that could not start.
                                //
                                // Rewriting a plan cannot un-observe a failure. Such a goal is
                                // still retired the ordinary ways — fulfilled when the fix lands,
                                // given up when the subgoal exhausts — so this strands nothing; it
                                // only removes the one route that discards the observation while
                                // it still holds.
                                if (com.walpro.autobuilder.run.build.BlockerTypes.isFromGate(g)) {
                                    log.warn("Refusing to prune subgoal [{}] — it was raised by {} from a "
                                                    + "direct observation of the artifact, so replanning cannot retire it",
                                            g.getId(),
                                            com.walpro.autobuilder.run.build.BlockerTypes.originatingGate(g));
                                    return;
                                }
                                // T4-DY: a subgoal whose work is done is fulfilled, not superseded:
                                // replanning away finished work hid it ("0 done") and made a merging
                                // run look stuck to the flat-root signal.
                                if (goalProgression.fulfilledInsteadOfPruned(g.getId(), context)) {
                                    log.info("Planner asked to prune subgoal [{}], but its criteria hold -- fulfilled instead", g.getId());
                                    return;
                                }
                                // T4-EI: a goal an import landed is the OPERATOR's input, kept on purpose. Field
                                // 2026-11-06 (firestarter-cashbook, twice): two minutes after the capability import
                                // was kept, the planner listed its goal under #SubGoalRemove as stale and appended
                                // the receiver's own finished spec in its place; the loop then deleted the imported
                                // code as a build fix. Replanning may refine such a goal's work, never retire it; it
                                // still closes the ordinary ways (fulfilled, or given up when it exhausts).
                                if (g.getPlanning().inputId() != null) {
                                    log.warn("T4-EI: refusing to prune subgoal [{}] -- an import the operator kept landed it ({}), "
                                            + "so replanning cannot retire it", g.getId(), g.getPlanning().inputId());
                                    return;
                                }
                                // Planner removal IS supersession — replacement work carries
                                // the obligation, so the retired goal becomes SUBSUMED (not
                                // GIVEN_UP), which T2-DR's closure rule treats as a
                                // legitimate pass-through rather than a blocker.
                                goalProgression.transitionGoal(g.getId(),
                                        com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED,
                                        "superseded by replanning",
                                        com.walpro.autobuilder.goal.SubsumptionReason.REPLACED);
                                if (g.getDescription() != null && !g.getDescription().isBlank()) {
                                    prunedDescriptions.add(g.getDescription().strip());
                                }
                                pruned[0]++;
                                log.info("Planner pruned subgoal [{}]: {}", g.getId(), entry);
                            },
                            () -> log.warn("Planner #SubGoalRemove: no active subgoal found for entry='{}'", entry)
                    );
        }

        // If currentSubGoalId is now terminal (T4-BC: SUBSUMED via SUPERSEDED, or pre-existing
        // GIVEN_UP path), advance to the next active subgoal.
        GoalView current = goalPlannerService.getCurrentSubGoal();
        if (current != null
                && (current.getStatus() == GoalStatus.GIVEN_UP
                        || current.getStatus() == GoalStatus.SUBSUMED)) {
            goalPlannerService.getRemainingGoals().stream().findFirst().ifPresentOrElse(
                    next -> {
                        try {
                            goalCommands.setCurrentSubGoal(next.getId());
                            log.info("Advanced current subgoal to [{}] after removal.", next.getId());
                        } catch (Exception e) {
                            log.warn("Could not advance current subgoal after removal: {}", e.getMessage());
                        }
                    },
                    () -> log.warn("All subgoals given up after removal — no active subgoal remains.")
            );
        }
        return prunedDescriptions;
    }

    /**
     * T1-EI: process #SubGoalReactivate ids the LLM emitted. Reactivates each goal via the
     * existing {@link com.walpro.autobuilder.goal.GoalCommands#reactivateGoal(String)} path; unknown ids are logged
     * and ignored. Clears any pending reproposal count on the reactivated goal.
     */
    private CycleContextData applyExplicitReactivations(PlannerOutcome outcome, CycleContextData context) {
        if (outcome == null) return context;
        List<String> ids = outcome.reactivateGoalIds();
        if (ids == null || ids.isEmpty()) return context;

        for (String id : ids) {
            List<String> flipped = goalCommands.reactivateGoal(id);
            if (flipped.isEmpty()) {
                log.warn("T1-EI: #SubGoalReactivate ignored — goalId={} unknown or already ACTIVE", id);
                continue;
            }
            log.info("T1-EI: #SubGoalReactivate flipped {} goal(s) back to ACTIVE (target={})",
                    flipped.size(), id);
            goalCommands.clearReproposals(id);
            goalPlannerService.incrementGoalMetadataInt(id, com.walpro.autobuilder.goal.GoalWorkingState.REACTIVATIONS);
        }
        return context;
    }

    private static final SubgoalAdoption.Adoption NOTHING_ADOPTED =
            new SubgoalAdoption.Adoption(null, 0, List.of(), List.of(), List.of(), Map.of());

    private SubgoalAdoption.Adoption injectOutcomeGoals(PlannerOutcome outcome, String parentGoalId,
                                                        Map<String, Set<String>> undefinedPerDescription,
                                                        CycleContextData ctx, List<String> retiredThisResponse) {
        if (outcome == null || !outcome.updated()) return NOTHING_ADOPTED;
        String cycleName = ctx != null ? ctx.cycleName() : null;
        var adoption = subgoalAdoption.adopt(proposal(outcome, parentGoalId, undefinedPerDescription),
                retiredThisResponse, true, cycleName);
        if (adoption.considered() == 0) return NOTHING_ADOPTED;

        log.info("Planner outcome message: {}", outcome.message());

        // T5-I: one wave applied — tallies for the in-cycle planning pass.
        if (behaviourLogger != null && (adoption.adopted() > 0 || !adoption.skipped().isEmpty())) {
            behaviourLogger.planningRun(cycleName, adoption.parentGoalId(), "cycle-planning",
                    adoption.adopted(), adoption.skipped().size(), plannerReason(outcome));
        }
        return adoption;
    }

    private CycleContextData refreshGoalState(CycleContextData ctx) {
        if (ctx == null) return null;

        GoalView root = goalPlannerService.getRootGoal();
        GoalView current = goalProgression.settleCurrentSubGoal();

        String rootId = root != null ? root.getId() : ctx.currentGoalId();
        String rootDesc = root != null ? purposeService.specification() : ctx.currentGoalDescription();

        String subId = current != null ? current.getId() : ctx.currentSubGoalId();
        String subDesc = current != null ? current.getDescription() : ctx.currentSubGoalDescription();

        // T3-BD: reload acceptance criteria from the (possibly newly set) current subgoal so that
        // the evaluator running later in the same cycle sees freshly injected criteria rather than
        // the stale empty list captured at cycle-start by CycleContextCoordinator.
        @SuppressWarnings("unchecked")
        List<String> subgoalCriteria = current != null && current.getMetadata() != null
                && current.getAcceptanceCriteria() instanceof List<?> declared
                ? (List<String>) declared
                : List.of();

        // T3-BH: reload currentSubGoalParentId and planRationale so that agents running later
        // in the same cycle (e.g. evolution in bootstrap) see the sibling context injected by
        // this planner run. CycleContextCoordinator only populates these at cycle-start, before
        // the planner has injected new subgoals or stored the plan rationale.
        String parentId = current != null ? current.getParentId() : ctx.currentSubGoalParentId();
        String planRationale = null;
        if (parentId != null) {
            GoalView parentGoal = goalPlannerService.getGoalById(parentId);
            if (parentGoal != null) {
                planRationale = parentGoal.getPlanning().rationale();
            }
        }

        // T2-DL: re-query abandoned-goal clusters so the planner sees context against
        // whatever subgoal description is now current (analysis may have shifted it mid-cycle).
        String probe = subDesc != null ? subDesc : rootDesc;
        List<AbandonedGoalCluster> relatedAbandoned = probe != null
                ? abandonedGoalQueryService.findRelatedAbandonedGoals(probe)
                : List.of();

        return ctx
                .withCurrentGoalId(rootId)
                .withCurrentGoalDescription(rootDesc)
                .withCurrentSubGoalId(subId)
                .withCurrentSubGoalDescription(subDesc)
                .withRemainingGoals(goalPlannerService.getRemainingGoals())
                .withCompletedGoals(goalPlannerService.getCompletedGoals())
                .withCurrentSubGoalCriteria(subgoalCriteria.isEmpty() ? null : subgoalCriteria)
                // T1-GU: the stamp travels with the criteria it indexes. Refreshed alone, the criteria of a
                // newly current subgoal were read with the previous subgoal's AUTHORED indices (2026-11-17: a
                // build-fix subgoal stamped 5 of 5 AUTHORED reached the evaluator with only [1] advisory).
                .withCurrentSubGoalAuthoredCriteria(subgoalCriteria.isEmpty() ? null
                        : com.walpro.autobuilder.goal.CriteriaBinding.authoredIndices(current, subgoalCriteria.size()))
                .withCurrentSubGoalParentId(parentId)
                .withPlanRationale(planRationale)
                .withRelatedAbandonedGoals(relatedAbandoned);
    }

}
