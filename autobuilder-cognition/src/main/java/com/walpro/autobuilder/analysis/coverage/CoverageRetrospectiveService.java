package com.walpro.autobuilder.analysis.coverage;

import com.walpro.autobuilder.capability.api.CoverageReviewCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * T3-BN: Compares the root goal's stated requirements against the subgoals that were
 * attempted (COMPLETED or GIVEN_UP). If significant features are missing — i.e. they
 * appear in the root description but were never targeted by any subgoal — the service
 * returns them as new subgoal descriptions so the caller can reinject them before
 * declaring GOAL_EXHAUSTED.
 * <p>
 * Returns an empty list when all requirements appear to be covered, or on any LLM error
 * (conservative fallback — allows GIVEN_UP to proceed rather than looping forever).
 */
@Slf4j
@Component
public class CoverageRetrospectiveService {

    private final CoverageReviewCapability reviewer;
    private final CapabilityRunner runner;

    public CoverageRetrospectiveService(CoverageReviewCapability reviewer, CapabilityRunner runner) {
        if (!reviewer.descriptor().contracts().contains(CoverageReviewCapability.CONTRACT)) {
            throw new IllegalArgumentException("Coverage reviewer " + reviewer.descriptor().reference()
                    + " does not answer the coverage review contract " + CoverageReviewCapability.CONTRACT);
        }
        this.reviewer = reviewer;
        this.runner = runner;
    }

    /**
     * Asks for the features in {@code rootDescription} that are not covered
     * by any of the terminal goals in {@code allGoals}.
     *
     * @param rootDescription the original root goal specification
     * @param allGoals        all goals in the goal map (terminal and active)
     * @return list of missing feature descriptions to inject as new subgoals;
     *         empty if all covered or on LLM failure
     */
    public List<String> findMissingFeatures(String rootDescription, List<? extends GoalView> allGoals) {
        return reviewMissingFeatures(rootDescription, allGoals).orElse(List.of());
    }

    /**
     * Answer-bearing variant: distinguishes "reviewed and found no gaps" from "no answer"
     * (LLM failure / empty response). The completion edge must treat the two differently —
     * on 2026-07-02 the reviewer timed out 3×, the abstain collapsed into "no gaps", and the
     * root COMPLETED with two of the spec's three resources never decomposed at all (false
     * completion #2). Absent observation defers completion; it must never grant it.
     *
     * @return {@code Optional.empty()} when no answer could be obtained;
     *         {@code Optional.of(list)} when the review ran (empty list = genuinely no gaps —
     *         blank description / nothing attempted count as reviewable "no gaps to report")
     */
    public Optional<List<String>> reviewMissingFeatures(String rootDescription, List<? extends GoalView> allGoals) {
        if (rootDescription == null || rootDescription.isBlank()) {
            log.warn("root description is blank — skipping coverage retrospective");
            return Optional.of(List.of());
        }

        List<CoverageReviewCapability.Attempted> attempted = allGoals.stream()
                .filter(g -> g.getStatus() == GoalStatus.COMPLETED || g.getStatus() == GoalStatus.GIVEN_UP)
                .map(g -> new CoverageReviewCapability.Attempted(g.getDescription(), g.getStatus() == GoalStatus.COMPLETED))
                .toList();

        if (attempted.isEmpty()) {
            log.info("no terminal goals found — skipping retrospective (nothing was attempted)");
            return Optional.of(List.of());
        }

        var scope = new CapabilityRunner.Scope("coverage-review",
                allGoals.stream().filter(g -> g.getParentId() == null).map(GoalView::getId).toList());
        var request = new CoverageReviewCapability.Request(rootDescription, attempted, scope.cycle());
        String why;
        switch (runner.run(reviewer, request, scope, answer -> answer instanceof CoverageReviewCapability.Reviewed)) {
            case CapabilityResult.Failure<CoverageReviewCapability.Answer> failure -> why = failure.explanation();
            case CapabilityResult.Success<CoverageReviewCapability.Answer> success -> {
                if (success.output() instanceof CoverageReviewCapability.Reviewed reviewed) return Optional.of(reviewed.missing());
                why = ((CoverageReviewCapability.Unusable) success.output()).reason();
            }
        }
        log.warn("NO coverage result ({}) — caller decides (completion defers, give-up proceeds).", why);
        return Optional.empty();
    }
}
