package com.walpro.autobuilder.analysis.scope;

import com.walpro.autobuilder.capability.api.ScopeReviewCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.analysis.DiffSummarizer;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.ScopeGuardResult;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.analysis.GoalReadings;
import com.walpro.autobuilder.graph.scope.ScopeActionRegistrar;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import com.walpro.autobuilder.run.analysis.ScopeAssessment;
import com.walpro.autobuilder.run.analysis.ScopeFit;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Prevents committing goal-progress drift when the produced diff is out-of-scope for the current subgoal.
 *
 * Conservative behavior:
 * - only acts when EVOLUTION occurred and projectDiff exists
 * - only an answer that the change is outside its goal holds progress back
 * - does not auto-switch subgoals (planner remains the reconciler)
 */

@Slf4j
@Component
public class DefaultSubgoalScopeGuard implements SubgoalScopeGuard {

    private final ScopeReviewCapability reviewer;
    private final CapabilityRunner runner;
    private final GoalReadings goalPlannerService;
    private final ScopeActionRegistrar scopeActionRegistrar;

    public DefaultSubgoalScopeGuard(ScopeReviewCapability reviewer, CapabilityRunner runner, GoalReadings goalPlannerService,
                                    ScopeActionRegistrar scopeActionRegistrar) {
        if (!reviewer.descriptor().contracts().contains(ScopeReviewCapability.CONTRACT)) {
            throw new IllegalArgumentException("Scope reviewer " + reviewer.descriptor().reference()
                    + " does not answer the scope review contract " + ScopeReviewCapability.CONTRACT);
        }
        this.reviewer = reviewer;
        this.runner = runner;
        this.goalPlannerService = goalPlannerService;
        this.scopeActionRegistrar = scopeActionRegistrar;
    }

    @Override
    public CycleContextData guard(CycleContextData ctx) {
        if (ctx == null) return null;

        // Make scope assessment strictly per-cycle (avoid stale carryover).
        // T4-BZ-2: the result is a context field; DerivedFacts.scopeOutOfScope/
        // subgoalScopeMismatch read it.
        ctx = ctx
                .withScopeGuardResult(null)
                // bridge hygiene: REST-injected/recorded stored entries are consumed here too
                .withBestMatchSubGoalId(null);

        // Only meaningful if we have a subgoal and a diff.
        if (ctx.currentSubGoalId() == null || ctx.currentSubGoalId().isBlank()) return ctx;

        ProjectDiffResult diff = ctx.projectDiff();
        if (diff == null) return ctx;

        // Only when something actually changed (avoid blocking on no-op cycles).
        if (!DerivedFacts.evolutionOccurred(ctx)) return ctx;

        boolean noChanges =
                (diff.changedFiles() == null || diff.changedFiles().isEmpty())
                        && (diff.deletedPaths() == null || diff.deletedPaths().isEmpty());
        if (noChanges) {
            return ctx;
        }

        ScopeReviewCapability.Answer answer;
        try {
            answer = ask(ctx, diff);
        } catch (Exception e) {
            // fail open
            log.warn("Scope guard failed open: {}", e.getMessage());
            return ctx;
        }
        ScopeAssessment assessment = switch (answer) {
            case ScopeReviewCapability.Within within -> new ScopeAssessment(ScopeFit.IN_SCOPE, within.message(), null);
            case ScopeReviewCapability.Partly partly -> new ScopeAssessment(ScopeFit.PARTIAL, partly.message(), null);
            case ScopeReviewCapability.Outside outside ->
                    new ScopeAssessment(ScopeFit.OUT_OF_SCOPE, outside.message(), outside.betterGoal());
            case ScopeReviewCapability.Unusable unusable -> null;
        };
        if (assessment == null) return ctx;   // no answer holds nothing back

        try {
            scopeActionRegistrar.registerScope(ctx, assessment);
        } catch (Exception e) {
            log.warn("Failed to persist scope assessment: {}", e.getMessage());
        }

        if (assessment.fit() != ScopeFit.OUT_OF_SCOPE) return ctx;

        String best = assessment.bestMatchingSubGoalId();

        log.info(
                "Subgoal scope mismatch: OUT_OF_SCOPE subGoalId={} bestMatch={} msg={}",
                ctx.currentSubGoalId(), best, assessment.message()
        );

        // T2-EM: a structural repair leaf's actuator must not be disarmed while its named gap
        // is still open. The leaf exists precisely to close a deterministically-verified gap;
        // an LLM out-of-scope opinion cannot outrank that open-gap fact — suppressing
        // evaluation/merge here leaves the run unable to close (the structural guard refuses)
        // AND unable to fix (the only fixer is disarmed): run 20's 63-minute spin.
        if (goalPlannerService.isOpenStructuralRepairLeaf(ctx.currentSubGoalId())) {
            log.info("T2-EM: scope-mismatch suppression skipped for structural repair leaf {} — its named gap is still open (the gap is the scope)",
                    ctx.currentSubGoalId());
            return ctx;
        }

        // If no usable best match, record the unresolved mismatch result and request replan.
        if (best == null || best.isBlank() || best.equals(ctx.currentSubGoalId())) {
            return ctx.withScopeGuardResult(ScopeGuardResult.MISMATCH)
                    .issueRequest(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "subgoal-scope-guard", ChannelRequest.horizonFromDecay(1.0, 0.05)));
        }

        return ctx
                .withBestMatchSubGoalId(best)
                .withScopeGuardResult(ScopeGuardResult.OUT_OF_SCOPE);
    }

    /** The reviewer asked about the cycle's change and the subgoal it was made for; an attempt, as any answer may hold it back. */
    private ScopeReviewCapability.Answer ask(CycleContextData ctx, ProjectDiffResult diff) {
        var deleted = diff.deletedPaths() == null ? List.<String>of() : List.copyOf(diff.deletedPaths());
        var change = new ScopeReviewCapability.Change(diff.changedFiles() == null ? Map.of() : diff.changedFiles(), deleted,
                diff.summary(), DiffSummarizer.summarizeForPrompt(diff.structuredDiff()));
        var request = new ScopeReviewCapability.Request(
                new ScopeReviewCapability.Goal(ctx.currentSubGoalId(), ctx.currentSubGoalDescription()),
                goals(goalPlannerService.getRemainingGoals()), goals(goalPlannerService.getCompletedGoals()), change, ctx.cycleName());
        return switch (runner.run(reviewer, request, CapabilityRunner.Scope.of(ctx),
                answer -> !(answer instanceof ScopeReviewCapability.Unusable))) {
            case CapabilityResult.Success<ScopeReviewCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<ScopeReviewCapability.Answer> failure -> {
                log.warn("Scope review was not made: {}", failure.explanation());
                yield new ScopeReviewCapability.Unusable(failure.explanation(), null);
            }
        };
    }

    private static List<ScopeReviewCapability.Goal> goals(List<? extends GoalView> goals) {
        return goals == null ? List.of() : goals.stream().filter(Objects::nonNull)
                .map(goal -> new ScopeReviewCapability.Goal(goal.getId(), goal.getDescription())).toList();
    }
}
