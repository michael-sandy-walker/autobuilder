package com.walpro.autobuilder.core.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.walpro.autobuilder.core.build.BuildBlock;
import com.walpro.autobuilder.run.DeliberationMode;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.run.goal.GoalView;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.StrategyView;
import com.walpro.autobuilder.run.DerivedFacts;

@Slf4j
@Component
@RequiredArgsConstructor
public class ExecutionEligibilityExplainer {

    // T3-BR: cap on consecutive evaluator re-runs against the same evolution fingerprint
    // when criteria remain unbanked. Beyond this cap, evaluation is blocked and the agent
    // emits REPLAN_REQUESTED so the planner can re-decompose.
    public static final int EVALUATOR_REPEAT_RETRY_CAP = 3;

    private final FileVariantCollector fileVariantCollector;

    private final com.walpro.autobuilder.goal.GoalTree goalTree;

    /** T1-DT: optional — only present when {@code autobuilder.build.enabled=true}. */
    @Setter
    @Autowired(required = false)
    private BuildBlock buildBlock;

    public List<String> explainBlockers(String role, StrategyView ctx) {
        List<String> blockers = new ArrayList<>();
        if (ctx == null) {
            blockers.add("context is null");
            return blockers;
        }

        // T1-DT: hard build-block — while COMPILE_ERROR is carried, only build-fix-related
        // roles (planner if no BUILD_FIX subgoal active; evolution/merge only
        // when current subgoal is BUILD_FIX) are eligible. Pre-empts all role-specific gating
        // below to ensure the system cannot advance feature work on a broken build.
        if (heldByBrokenBuild(role, ctx)) {
            blockers.add("build_blocked");
            return blockers;
        }


        // Role-signal expectations
        switch (role == null ? "" : role.toLowerCase()) {

            case "evolution" -> {
                if (ctx.merged()) {
                    blockers.add("merge already occurred in this cycle — post-merge evolution blocked");
                    return blockers;
                }

                if (!ctx.hasWindowAtLeast("evolution", 0.10)) {
                    blockers.add("missing strong ROLE_EVOLUTION (>=0.10)");
                    return blockers;
                }

                if (!subGoalInWork(ctx)) {
                    blockers.add("missing subgoal");
                    return blockers;
                }

                // T4-MK: merge's turn comes before a new evolution of the same subgoal while the journal holds an
                // accepted candidate for it that no merge integrated. The journal is the source of that fact; the graph
                // snapshot this used to ask is a view of it.
                if (fileVariantCollector.hasPendingFor(ctx, ctx.currentSubGoalId())) {
                    blockers.add("an accepted candidate for this subgoal is still waiting for merge");
                }
                return blockers;
            }

            case "evaluation" -> {
                if (!ctx.hasWindowAtLeast("evaluation", 0.10)) {
                    blockers.add("missing strong ROLE_EVALUATION (>=0.10)");
                }

                if (ctx.projectDiff() == null) {
                    blockers.add("missing project diff");
                }

                String lastEvalFp = ctx.lastEvaluatedEvolutionFingerprint();
                String nowFp = ctx.lastEvolutionFingerprint();
                boolean alreadyEvaluatedThisFingerprint = lastEvalFp != null && Objects.equals(nowFp, lastEvalFp);
                if (alreadyEvaluatedThisFingerprint) {
                    // When the system is stagnating or stuck in repetition, allow re-evaluation even on
                    // the same fingerprint — otherwise the evaluator never gets a chance to report the
                    // stagnation signal that drives exhaustion detection.
                    boolean stagnationPresent = ctx.hasOpenRequest(BasicSignals.STAGNATION)
                            || ctx.hasOpenRequest(BasicSignals.REPETITION_DETECTED);

                    // T3-BR: criteria-aware fingerprint-repeat guard. The original boolean guard
                    // (block whenever fingerprint repeats) was too coarse — fingerprint identity is
                    // not a sufficient cache key when criteria can be added mid-subgoal (T3-BE) or
                    // when the prior evaluation returned partial assessments. Refined logic:
                    //   - subgoal has no defined criteria → preserve the original block (T2-CD path).
                    //   - all defined criteria are banked → skip re-evaluation (fast path).
                    //   - criteria unbanked but retries < cap → allow re-evaluation.
                    //   - criteria unbanked and retries >= cap → block; EvaluationCoordinator has emitted
                    //     REPLAN_REQUESTED so the planner can re-decompose.
                    String sgId = ctx.currentSubGoalId();
                    boolean hasCriteriaDefined = sgId != null && hasCriteria(goalTree.getGoalById(sgId));

                    if (!hasCriteriaDefined) {
                        if (!stagnationPresent) {
                            blockers.add("already evaluated current evolution fingerprint");
                        }
                    } else {
                        boolean allCriteriaBanked = com.walpro.autobuilder.goal.CriteriaLedger.allBanked(goalTree.getGoalById(sgId));
                        boolean retriesExhausted = ctx.evaluatorRepeatRetries() >= EVALUATOR_REPEAT_RETRY_CAP;

                        if (allCriteriaBanked) {
                            if (!stagnationPresent) {
                                blockers.add("already evaluated current evolution fingerprint and all criteria banked");
                            }
                        } else if (retriesExhausted) {
                            if (!stagnationPresent) {
                                blockers.add("evaluator retry cap reached on repeated fingerprint with unbanked criteria");
                            }
                        }
                        // else: criteria still unbanked and retries below cap — allow re-evaluation.
                    }
                }

                // Evaluation must not run before evolution in the same cycle, otherwise the
                // fitness ranking may put evaluation first and it re-evaluates a stale prior diff.
                // EVOLUTION_NOOP is an unverified LLM claim that the current output already
                // satisfies the subgoal; evaluation must run to verify before downstream
                // promotes the subgoal to FULFILLED.
                if (!ctx.evolutionRanThisCycle() && !ctx.hasOpenRequest(BasicSignals.EVOLUTION_NOOP)) {
                    boolean hasUnevaluatedPriorEvolution = nowFp != null && !Objects.equals(nowFp, lastEvalFp);
                    if (!hasUnevaluatedPriorEvolution) {
                        blockers.add("evolution has not run this cycle and no unevaluated prior evolution exists");
                    }
                }

                return blockers;
            }


            case "merge" -> {
                if (!ctx.hasWindow("merge")) {
                    blockers.add("missing ROLE_MERGE");
                    return blockers;
                }

                // T1-BP: no active subgoal => no merge (safety net mirrors the evolution guard)
                if (ctx.currentSubGoalId() == null || ctx.currentSubGoalId().isBlank()) {
                    blockers.add("no active subgoal — merge blocked");
                    return blockers;
                }

                if (!hasAcceptedVariant(ctx)) {
                    blockers.add("missing variant");
                }

                // T1-CD: hasAnyVariant() now returns true only when ACCEPTED variants exist on
                // disk, so checking ctx.mutationState() here is redundant and would incorrectly
                // block cross-cycle merge recovery (where the current cycle has mutationState=null
                // but a prior cycle's accepted variant is still pending merge).

                if (DerivedFacts.subgoalScopeMismatch(ctx)) {
                    blockers.add("subgoal-scope mismatch");
                }

                return blockers;
            }


            case "planner" -> {
                if (DerivedFacts.scopeOutOfScope(ctx)) {
                    return blockers; // planner should be able to run
                }

                if (!ctx.hasWindowAtLeast("planner", 0.10)) {
                    blockers.add("missing strong ROLE_PLANNER (>=0.10)");
                    return blockers;
                }

                if (ctx.hasOpenRequest(BasicSignals.PLANNING_THROTTLED)) { // TODO: (not here) - also prune (sub)goals if necessary
                    if (!ctx.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 1.0)) {
                        blockers.add("planning throttled (disproportional inflow vs completion outflow)");
                        return blockers;
                    }
                    // REPLAN_REQUESTED >= 1.0 overrides PLANNING_THROTTLED
                }

                boolean hasSubGoal = ctx.currentSubGoalId() != null && !ctx.currentSubGoalId().isBlank();

                // Planner can bootstrap/repair goals
                boolean noGoalState = !hasSubGoal;

                boolean stagnating = ctx.hasOpenRequest(BasicSignals.STAGNATION)
                        || (ctx.goalProgress() == com.walpro.autobuilder.model.GoalProgressState.STAGNATING);

                boolean bootstrap = ctx.deliberationResult() != null
                        && ctx.deliberationResult().mode() == DeliberationMode.BOOTSTRAP;

                boolean needsInitialDecomposition = needsInitialRootDecomposition(ctx);

                boolean replanRequested = ctx.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 0.10);

                if (!noGoalState && !stagnating && !bootstrap && !needsInitialDecomposition && !replanRequested) {
                    blockers.add("neither noGoalState nor STAGNATION/BOOTSTRAP/needsInitialDecomposition/REPLAN_REQUESTED present");
                }

                return blockers;
            }

            default -> {
                blockers.add("unknown role gating");
                return blockers;
            }
        }
    }

    /**
     * Whether there is anything for {@code role} to work on, from facts alone -- no window, no request. What a strategy
     * without signals asks; {@link #canExecute} is the adaptive strategy's.
     */
    public boolean isPossible(String role, StrategyView ctx) {
        if (heldByBrokenBuild(role, ctx)) return false;
        return switch (role) {
            case "planner" -> true;
            case "evolution" -> !ctx.merged() && subGoalInWork(ctx)
                    && !fileVariantCollector.hasPendingFor(ctx, ctx.currentSubGoalId());
            case "evaluation" -> ctx.evolutionRanThisCycle() && ctx.projectDiff() != null;
            case "merge" -> ctx.currentSubGoalId() != null && hasAcceptedVariant(ctx) && !DerivedFacts.subgoalScopeMismatch(ctx);
            default -> false;
        };
    }

    /** T1-DT: while the build is broken only its repair goes on. */
    private boolean heldByBrokenBuild(String role, StrategyView ctx) {
        return buildBlock != null && buildBlock.isActive(ctx) && !buildBlock.isEligible(role, ctx);
    }

    private boolean subGoalInWork(StrategyView ctx) {
        if (ctx.currentSubGoalId() == null || ctx.currentSubGoalId().isBlank()) return false;
        GoalView current = goalTree.getCurrentSubGoal();
        return current != null && current.getId().equals(ctx.currentSubGoalId());
    }

    private boolean hasAcceptedVariant(StrategyView ctx) {
        try {
            return fileVariantCollector.hasAnyVariant(ctx);
        } catch (Exception e) {
            log.warn("Ignore message: " + e.getMessage(), e);
            return false;
        }
    }

    public boolean canExecute(String role, StrategyView ctx) {
        return explainBlockers(role, ctx).isEmpty();
    }

    public boolean needsInitialRootDecomposition(StrategyView ctx) {
        if (ctx == null) return false;

        String goalId = ctx.currentGoalId();
        String subGoalId = ctx.currentSubGoalId();

        if (goalId == null || goalId.isBlank()) return false;
        if (subGoalId == null || subGoalId.isBlank()) return false;

        // only when "we are sitting on the root"
        if (!goalId.equals(subGoalId)) return false;

        GoalView root = goalTree.getRootGoal();
        if (root == null) return false;

        Object plannedOnce = root.getMetadata() != null ? root.getMetadata().get(com.walpro.autobuilder.goal.GoalWorkingState.PLANNED_ONCE) : null;
        if (Boolean.TRUE.equals(plannedOnce)) return false;

        return true;
    }

    /** Whether the goal declares acceptance criteria (read off the goal, T4-MD step 6). */
    private static boolean hasCriteria(com.walpro.autobuilder.run.goal.GoalView goal) {
        return goal != null && !goal.getAcceptanceCriteria().isEmpty();
    }
}
