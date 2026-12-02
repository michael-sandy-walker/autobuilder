package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.domain.goal.CriterionId;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.kernel.verification.AssessmentTrustVerifier;

import java.util.*;

/**
 * Produces a completion report from state and trusted assessments. It checks
 * required subgoals and pending integrations, then counts distinct assessors for
 * each required criterion. A trusted negative assessment blocks that criterion.
 */
public final class GoalCompletionEvaluator {

    private final AssessmentTrustVerifier trustVerifier;

    public GoalCompletionEvaluator(
            AssessmentTrustVerifier trustVerifier
    ) {
        this.trustVerifier = trustVerifier;
    }

    public GoalCompletionReport evaluate(
            Goal goal,
            Set<EvidenceId> submittedEvidence,
            KernelSnapshot snapshot
    ) {

        List<CriterionId> satisfied = new ArrayList<>();
        List<CriterionId> unsatisfied = new ArrayList<>();
        List<String> blockers = new ArrayList<>();

        if (goal.status() != GoalStatus.ACTIVE) {
            blockers.add("Goal is not active");
        }

        if (snapshot.hasIncompleteRequiredSubGoals(
                goal.id())) {

            blockers.add("Required subgoals incomplete");
        }

        if (snapshot.hasPendingIntegrations(goal.id())) {
            blockers.add("Pending integrations");
        }

        if (goal.requiredCriteria().isEmpty()) {
            blockers.add(
                    "No mandatory completion criteria defined"
            );
        }

        for (CompletionCriterion criterion
                : goal.requiredCriteria()) {

            if (isSatisfied(
                    goal,
                    criterion,
                    submittedEvidence,
                    snapshot)) {

                satisfied.add(criterion.id());

            } else {
                unsatisfied.add(criterion.id());
            }
        }

        return new GoalCompletionReport(
                goal.id(),
                satisfied,
                unsatisfied,
                blockers
        );
    }

    private boolean isSatisfied(
            Goal goal,
            CompletionCriterion criterion,
            Set<EvidenceId> submittedEvidence,
            KernelSnapshot snapshot
    ) {

        var applicable = snapshot.assessments().stream()
                .filter(a -> a.goalId().equals(goal.id()))
                .filter(a ->
                        a.criterionId().equals(criterion.id())
                )
                .filter(a ->
                        trustVerifier.isApplicableAndTrusted(
                                a,
                                criterion,
                                submittedEvidence,
                                snapshot
                        )
                )
                .toList();

        boolean contradictoryAssessment =
                applicable.stream().anyMatch(a ->
                        a.outcome()
                                == AssessmentOutcome.NOT_SATISFIED
                );

        if (contradictoryAssessment) {
            return false;
        }

        long verifiedAssessors = applicable.stream()
                .filter(a ->
                        a.outcome()
                                == AssessmentOutcome.SATISFIED
                )
                .map(CriterionAssessment::assessor)
                .distinct()
                .count();

        return verifiedAssessors >=
                criterion.evidenceRequirement()
                        .minimumVerifiedAssessments();
    }
}