package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.core.deliberation.DeliberationDecision;
import com.walpro.autobuilder.run.DeliberationMode;
import com.walpro.autobuilder.run.DeliberationResult;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.ParticipationWindow;
import com.walpro.autobuilder.run.SignalReadout;
import com.walpro.autobuilder.run.SignalType;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;
import com.walpro.autobuilder.platform.behaviour.BehaviourEvent;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The default {@link ExecutionStrategy} (T4-MF): chooses by what is asked for and what has helped lately.
 *
 * <p>T4-BZ-4: explicit selection pass (the Q-a rule, checked 27/28 against the frozen-state
 * library before it was built):
 * <ol>
 *   <li>halt — pause/terminal facts end the pass before it starts (I1);</li>
 *   <li>candidates — the deliberation-mode gate's allowed roles (I4);</li>
 *   <li>ordering — descending lexicographic (explicit constraint, open-request urgency for
 *       the role, participation-window boost, base priority), deterministic tie-break by
 *       pipeline order planner→evolution→evaluation→merge (closes audit-Q3's
 *       jitter coin-flip with a stated rule);</li>
 *   <li>walk-down — first eligible role executes, one execution per role per cycle, a merge
 *       ends the cycle (I2); roles blocked at first pass get the T1-DK second-pass
 *       re-check (I10).</li>
 * </ol>
 * Replaces the fitness arithmetic (strength x recency summation, reinforce/attenuate on
 * stored role signals, evaluation bias, exploration jitter and the weak-signal nudge). Role
 * participation now rides {@link ParticipationWindow}s: progress re-grants the executed
 * role's window (+1.0 boost, the old reinforcement 1:1), no-progress shrinks it (x0.9, the
 * old attenuation 1:1).
 */
@Slf4j
@RequiredArgsConstructor
public class AdaptiveExecutionStrategy implements ExecutionStrategy {

    /** Boost of the re-grant a progressing role's window receives (old SUCCESS_REINFORCE 1:1). */
    private static final double SUCCESS_REGRANT_BOOST = 1.0;

    /** Q-a tie-break: the pipeline order. Stated rule, not arithmetic accident. */
    private static final List<String> PIPELINE_ORDER =
            List.of("planner", "evolution", "evaluation", "merge");

    /** (b) The requests addressed to each capability. */
    private static final Map<String, Set<SignalType>> ATTENTION = Map.of(
            "planner", BasicSignals.PLANNER_SIGNALS, "evolution", BasicSignals.EVOLUTION_SIGNALS,
            "evaluation", BasicSignals.EVALUATION_SIGNALS, "merge", BasicSignals.MERGE_SIGNALS);

    private final DeliberationService deliberationService;
    private final DeliberationExecutionGate deliberationGate;
    private final ExecutionEligibilityExplainer executionEligibilityExplainer;
    private final SignalAging signalAging;

    /** T5-H: optional behaviour trace logger. Setter so the @Bean factory method does not need a new arg. */
    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T4-J Phase 2: optional; the decay-equivalents of the start windows and of a re-grant. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.platform.TuningParameterStore tuningParameterStore;

    @Override
    public Signals startCycle(StrategyView cycle) {
        return StartSignals.seedIfEmpty(cycle, tuningParameterStore);
    }

    /** Requests and windows age every cycle, also one that ran nothing; only a cycle that ran can have been idle. */
    @Override
    public Signals endCycle(StrategyView cycle, boolean ran) {
        Signals aged = signalAging.age(cycle);
        return ran ? signalAging.replanWhenIdle(cycle.with(aged)) : aged;
    }

    /** Deliberates once; its proposals and result open the cycle. */
    @Override
    public CyclePlan begin(StrategyView cycle, Set<String> capabilities) {
        DeliberationDecision decision = deliberationService.deliberate(cycle);
        return new Selection(new CyclePlan.Opening(withProposals(decision.signals(), decision.result()), decision.result()),
                capabilities);
    }

    /** One cycle's selection: ranked once, then walked down, then once more for what was not eligible at first. */
    private final class Selection implements CyclePlan {
        private final Opening opening;
        private final Set<String> capabilities;
        private final DeliberationMode mode;

        /** Null until the first step is asked for. */
        private List<String> order;
        private final Map<String, Double> rankValues = new LinkedHashMap<>();
        /** Not eligible when their turn came; they get another once earlier steps have changed the cycle. */
        private final Set<String> blocked = new HashSet<>();
        private int first;
        private int second;

        Selection(Opening opening, Set<String> capabilities) {
            this.opening = opening;
            this.capabilities = capabilities;
            this.mode = opening.deliberation() != null ? opening.deliberation().mode() : DeliberationMode.UNDIRECTED;
        }

        @Override
        public Opening opening() {
            return opening;
        }

        @Override
        public Step next(StrategyView cycle) {
            if (shouldEndCycle(cycle)) return new Step.EndCycle("merged or halted");
            if (order == null) {
                rank(cycle);
                if (order.isEmpty()) {
                    log.info("DeliberationMode={} → no eligible roles. Ending pass.", mode);
                    return new Step.EndCycle("no capability in mode " + mode);
                }
            }
            while (first < order.size()) {
                String role = order.get(first++);
                if (!executionEligibilityExplainer.canExecute(role, cycle)) {
                    if (behaviourLogger != null) {
                        // T1-DT: build_blocked by its name, so the trace says why feature work waited on a red build.
                        List<String> blockers = executionEligibilityExplainer.explainBlockers(role, cycle);
                        behaviourLogger.agentSkipped(cycle.cycleName(), role,
                                blockers.contains("build_blocked") ? "build_blocked" : "can_execute_false");
                    }
                    blocked.add(role);
                    continue;
                }
                log.info("Next step: {}", role);
                if (behaviourLogger != null) behaviourLogger.agentSelected(cycle.cycleName(), role, rankValues.getOrDefault(role, 0.0));
                return new Step.Use(role);
            }
            // T1-DK: in the same order, so a dependency shows itself in the cycle's state and is not hard-wired.
            while (second < order.size()) {
                String role = order.get(second++);
                if (!blocked.contains(role) || !executionEligibilityExplainer.canExecute(role, cycle)) continue;
                log.info("Second-pass: role={} now eligible after earlier agents updated context", role);
                if (behaviourLogger != null) behaviourLogger.agentSelected(cycle.cycleName(), role, 0.0);
                return new Step.Use(role);
            }
            return new Step.EndCycle("every capability had its turn");
        }

        /** Progress re-grants the role's window, no progress shrinks it. */
        @Override
        public Signals observe(String role, StrategyView before, StrategyView after) {
            return hasProgressed(before, after) ? after.signals().grant(regrant(role)) : after.signals().shrink(role);
        }

        private void rank(StrategyView cycle) {
            order = capabilities.stream().filter(role -> deliberationGate.allows(mode, role))
                    .sorted(selectionComparator(cycle)).toList();
            if (order.isEmpty()) return;
            log.debug("Selection order this pass: {}", order);
            // Positional rank value (n..1, descending): agent_fitness_ranked keeps its shape (I9)
            // while the breakdown carries the rule's actual ordering keys.
            for (int i = 0; i < order.size(); i++) rankValues.put(order.get(i), (double) (order.size() - i));
            if (behaviourLogger == null) return;
            behaviourLogger.agentFitnessRanked(cycle.cycleName(), order.stream().map(role ->
                    new BehaviourEvent.AgentRanking(role, rankValues.get(role), selectionBreakdown(role, cycle))).toList());
            // T4-BO: taken before any step, so a signal a step changes is never read as what caused the step.
            behaviourLogger.signalSnapshot(cycle.cycleName(), SignalReadout.of(cycle).snapshot());
        }
    }

    /** Simple notion of "progress": any change in the carriers the selection layer reads. */
    private boolean hasProgressed(StrategyView before, StrategyView after) {
        if (!before.requests().open().equals(after.requests().open())) return true;
        return !before.windows().active().equals(after.windows().active());
    }

    // ------------------------------------------------------------------
    // The Q-a ordering: (a) explicit constraint > (b) open-request urgency for the role >
    // (c) window boost > (d) base priority > (e) pipeline-order tie-break.
    // ------------------------------------------------------------------

    private Comparator<String> selectionComparator(StrategyView ctx) {
        return Comparator
                .comparingInt((String role) -> constraintRank(role, ctx)).reversed()
                .thenComparing(Comparator.comparingDouble(
                        (String role) -> requestUrgencyFor(role, ctx)).reversed())
                .thenComparing(Comparator.comparingDouble(
                        (String role) -> ctx.windowBoost(role)).reversed())
                .thenComparing(Comparator.comparingDouble(
                        AdaptiveExecutionStrategy::basePriority).reversed())
                .thenComparing(AdaptiveExecutionStrategy::pipelineIndex);
    }

    /**
     * (a) Explicit constraints — each one a stated production intent, not derived arithmetic.
     * Currently exactly one, in full: while the build is broken, planner/evaluation order LAST
     * among the candidates (T1-DU: a stale strong ROLE_PLANNER window must not outrank the
     * build-fix work) — formerly the signed buildBrokenAdjustment fitness term.
     */
    private static int constraintRank(String role, StrategyView ctx) {
        if (ctx == null || !DerivedFacts.buildBroken(ctx)) return 0;
        return switch (role == null ? "" : role.toLowerCase()) {
            case "planner", "evaluation" -> -1;
            default -> 0;
        };
    }

    /** (b) Max urgency over open requests addressed to the role (attention set ∩ channel kinds). */
    private static double requestUrgencyFor(String role, StrategyView ctx) {
        if (ctx == null) return 0.0;
        double max = 0.0;
        for (SignalType t : ATTENTION.getOrDefault(role, Set.of())) {
            if (!BasicSignals.REQUEST_CHANNEL_KINDS.contains(t)) continue;
            max = Math.max(max, ctx.requestUrgency(t));
        }
        return max;
    }

    private static int pipelineIndex(String role) {
        int i = PIPELINE_ORDER.indexOf(role == null ? "" : role.toLowerCase());
        return i < 0 ? PIPELINE_ORDER.size() : i;
    }

    /** The rule's ordering keys, verbatim, so the behaviour trace shows why a role won (I9). */
    private Map<String, Double> selectionBreakdown(String role, StrategyView ctx) {
        Map<String, Double> out = new LinkedHashMap<>();
        out.put("constraint", (double) constraintRank(role, ctx));
        out.put("urgency", requestUrgencyFor(role, ctx));
        out.put("window", ctx.windowBoost(role));
        out.put("priority", basePriority(role));
        out.put("pipeline", (double) pipelineIndex(role));
        return out;
    }

    /** (d) What comes first when nothing else speaks: the later in the pipeline, the sooner finished work lands. */
    private static double basePriority(String role) {
        return switch (role) {
            case "planner" -> 1.0;
            case "evaluation" -> 2.0;
            case "evolution" -> 3.0;
            case "merge" -> 4.0;
            default -> 0.0;
        };
    }

    /**
     * Progress re-grants the executed role's window: +1.0 boost (capped, exactly the old
     * reinforcement), age reset, validity re-derived from the decay-equivalent — the T4-J
     * tuning hook survives on the same parameter name until T4-BZ-5 re-points it.
     */
    private ParticipationWindow regrant(String role) {
        double decayEquivalent = tuningParameterStore != null
                ? tuningParameterStore.get("signal-decay.reinforce-default", 0.05)
                : 0.05;
        return ParticipationWindow.of(role, SUCCESS_REGRANT_BOOST, decayEquivalent, "reinforce");
    }

    /** T4-BZ-3/4: what a deliberation proposes: requests are opened, participation is granted. */
    private static Signals withProposals(Signals signals, DeliberationResult result) {
        Signals out = signals;
        if (result == null) return out;
        if (result.proposedRequests() != null) for (var request : result.proposedRequests()) out = out.issue(request);
        if (result.proposedWindows() != null) for (var window : result.proposedWindows()) out = out.grant(window);
        return out;
    }

    /**
     * T4-AI-3: named cycle-termination reasons. MERGED keeps its historical semantics (a merge
     * ends the cycle immediately). HALT_SIGNAL_PRESENT is the mid-cycle extension of the T1-DL
     * cycle-start check: producers like PlanningCoordinator's empty-backlog-injection-limit raise
     * GOAL_EXHAUSTED/SYSTEM_PAUSED DURING the cycle, and the remaining agents previously kept
     * executing against a tree the producer had just declared halted — the halt was honored one
     * cycle late.
     */
    enum CycleTerminationReason { NONE, MERGED, HALT_SIGNAL_PRESENT }

    private CycleTerminationReason terminationReason(StrategyView ctx) {
        if (ctx == null) return CycleTerminationReason.NONE;
        if (ctx.merged()) return CycleTerminationReason.MERGED;
        // Same predicate as the cycle-start T1-DL check, now honored mid-cycle too.
        if (DerivedFacts.goalExhausted(ctx) || DerivedFacts.systemPaused(ctx)) {
            return CycleTerminationReason.HALT_SIGNAL_PRESENT;
        }
        return CycleTerminationReason.NONE;
    }

    private boolean shouldEndCycle(StrategyView ctx) {
        CycleTerminationReason reason = terminationReason(ctx);
        if (reason == CycleTerminationReason.NONE) return false;
        if (reason == CycleTerminationReason.HALT_SIGNAL_PRESENT) {
            // Field marker: a halt raised mid-cycle now ends the cycle immediately instead of
            // one cycle late (T4-AI-3).
            log.info("T4-AI-3: cycle ends mid-flight — {}", reason);
        } else {
            log.debug("Cycle termination: {}", reason);
        }
        return true;
    }

}
