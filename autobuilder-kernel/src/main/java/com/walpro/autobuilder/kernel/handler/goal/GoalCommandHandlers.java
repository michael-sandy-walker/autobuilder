package com.walpro.autobuilder.kernel.handler.goal;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.goal.AssessGoalCriterion;
import com.walpro.autobuilder.kernel.command.goal.FulfillGoal;
import com.walpro.autobuilder.kernel.command.goal.RecordGoalDisposition;
import com.walpro.autobuilder.kernel.command.goal.UpdateGoalDefinition;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.VerificationStatus;
import com.walpro.autobuilder.kernel.domain.goal.CompletionCriterion;
import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;
import com.walpro.autobuilder.kernel.domain.goal.GoalFulfillment;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessed;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessmentSuperseded;
import com.walpro.autobuilder.kernel.event.goal.GoalActivated;
import com.walpro.autobuilder.kernel.event.goal.GoalDefinitionChanged;
import com.walpro.autobuilder.kernel.event.goal.GoalFailed;
import com.walpro.autobuilder.kernel.event.goal.GoalSubsumed;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.event.goal.GoalFulfilled;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.lifecycle.GoalCompletionEvaluator;
import com.walpro.autobuilder.kernel.lifecycle.GoalLifecycle;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Journal decisions for goal definition, assessment, disposition and fulfillment. */
public final class GoalCommandHandlers {
    private GoalCommandHandlers() {}

    public static List<CommandHandler<?>> all() {
        return List.of(handler(UpdateGoalDefinition.class, GoalCommandHandlers::define),
                handler(AssessGoalCriterion.class, GoalCommandHandlers::assess),
                handler(RecordGoalDisposition.class, GoalCommandHandlers::dispose),
                handler(FulfillGoal.class, GoalCommandHandlers::fulfill));
    }

    private static KernelDecision define(UpdateGoalDefinition command, KernelSnapshot snapshot, DecisionContext context) {
        var requested = command.definition();
        var visited = new HashSet<GoalId>();
        visited.add(requested.id());
        var parent = requested.parentGoalId();
        while (parent.isPresent()) {
            var id = parent.get();
            if (!visited.add(id)) return Rejected.of(RejectionCode.INVALID_COMMAND, "Goal parent cycle");
            var ancestor = snapshot.goals().get(id);
            if (ancestor == null) return Rejected.of(RejectionCode.PARENT_GOAL_NOT_FOUND);
            parent = ancestor.parentGoalId();
        }
        if (command.relationships().stream().anyMatch(r -> !r.target().equals(requested.id())
                || r.source().equals(r.target()) || !snapshot.containsGoal(r.source()))) {
            return Rejected.of(RejectionCode.INVALID_COMMAND, "Invalid incoming goal relationship");
        }
        var previous = snapshot.goals().get(requested.id());
        var definition = requested.withStatus(previous == null ? GoalStatus.ACTIVE : previous.status());
        var changed = new GoalDefinitionChanged(definition, command.relationships(), command.sourceReference());
        if (previous == null || previous.status() != GoalStatus.FULFILLED || previous.requiredCriteria().isEmpty()
                || previous.specification().equals(definition.specification())
                && new HashSet<>(previous.requiredCriteria()).equals(new HashSet<>(definition.requiredCriteria()))) {
            return Accepted.of(changed);
        }
        var events = new ArrayList<DomainEvent>();
        events.add(changed);
        events.addAll(transition(previous.status(), new GoalDispositionRecorded(previous.id(),
                GoalDispositionRecorded.Kind.REOPENED, Set.of(), "A required goal definition changed")));
        events.addAll(reopenStaleClosures(snapshot, previous.id(), "A required goal definition changed"));
        return new Accepted(events);
    }

    /**
     * A fulfilled parent relied on the fulfilled status of each required child. Once {@code childId} is open again,
     * every fulfilled ancestor reached through required links is no longer validly closed and reopens.
     */
    private static List<DomainEvent> reopenStaleClosures(KernelSnapshot snapshot, GoalId childId, String reason) {
        var events = new ArrayList<DomainEvent>();
        var child = childId;
        var parent = snapshot.goals().get(child).parentGoalId().map(snapshot.goals()::get).orElse(null);
        while (parent != null && parent.status() == GoalStatus.FULFILLED && snapshot.goalRelationships()
                .contains(new GoalRelationship(parent.id(), child, GoalRelationshipType.REQUIRED_SUBGOAL))) {
            events.addAll(transition(parent.status(), new GoalDispositionRecorded(parent.id(),
                    GoalDispositionRecorded.Kind.REOPENED, Set.of(), reason)));
            child = parent.id();
            parent = parent.parentGoalId().map(snapshot.goals()::get).orElse(null);
        }
        return events;
    }

    private static KernelDecision assess(AssessGoalCriterion command, KernelSnapshot snapshot, DecisionContext context) {
        var assessment = command.assessment();
        var evidence = command.evidence();
        var goal = snapshot.goals().get(assessment.goalId());
        if (goal == null) return Rejected.of(RejectionCode.GOAL_NOT_FOUND);
        if (!snapshot.isGoalActive(goal.id())) return Rejected.of(RejectionCode.GOAL_NOT_ACTIVE);
        var criterion = goal.completionCriteria().stream().filter(c -> c.id().equals(assessment.criterionId())).findFirst();
        if (criterion.isEmpty() || !applicable(assessment, criterion.get(), snapshot)) {
            return Rejected.of(RejectionCode.EVIDENCE_VERSION_MISMATCH);
        }
        if (snapshot.containsEvidence(evidence.id())) return Rejected.of(RejectionCode.EVIDENCE_ALREADY_EXISTS);
        if (!assessment.assessor().equals(context.actor()) || !assessment.assessor().equals(evidence.producer())
                || !assessment.supportingEvidence().equals(Set.of(evidence.id()))
                || !assessment.evaluatedVersions().equals(evidence.evaluatedVersions())
                || !new EvidenceSubject.GoalSubject(goal.id()).equals(evidence.subject())
                || !criterion.get().evidenceRequirement().acceptedTypes().contains(evidence.type())
                || assessment.assessedAt().isAfter(context.decisionTime()) || evidence.recordedAt().isAfter(assessment.assessedAt())) {
            return Rejected.of(RejectionCode.INVALID_EVIDENCE);
        }
        var previous = snapshot.assessments().stream().filter(a -> a.goalId().equals(goal.id())
                && a.criterionId().equals(assessment.criterionId()) && a.assessor().equals(assessment.assessor())).findFirst();
        return Accepted.of(new EvidenceRecorded(evidence), previous.<com.walpro.autobuilder.kernel.event.DomainEvent>map(a ->
                new CriterionAssessmentSuperseded(a.assessmentId(), assessment, "New assessment for this criterion and assessor"))
                .orElseGet(() -> new CriterionAssessed(assessment)));
    }

    private static KernelDecision dispose(RecordGoalDisposition command, KernelSnapshot snapshot, DecisionContext context) {
        var disposition = command.disposition();
        var goal = snapshot.goals().get(disposition.goalId());
        if (goal == null) return Rejected.of(RejectionCode.GOAL_NOT_FOUND);
        if (disposition.followUp().contains(goal.id()) || !disposition.followUp().stream().allMatch(snapshot::containsGoal)) {
            return Rejected.of(RejectionCode.GOAL_NOT_FOUND, "Unknown follow-up goal");
        }
        if ((disposition.kind() == GoalDispositionRecorded.Kind.DELEGATED
                || disposition.kind() == GoalDispositionRecorded.Kind.GRADUATED) && disposition.followUp().isEmpty()) {
            return Rejected.of(RejectionCode.INVALID_COMMAND, "Delegation and graduation require follow-up goals");
        }
        if (GoalLifecycle.afterDisposition(goal.status(), disposition.kind()).isEmpty()) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        var events = new ArrayList<>(transition(goal.status(), disposition));
        if (disposition.kind() == GoalDispositionRecorded.Kind.REOPENED) {
            events.addAll(reopenStaleClosures(snapshot, goal.id(), "A required goal reopened"));
        }
        return new Accepted(events);
    }

    /** The disposition, followed by the status event when it moves the goal; a re-entry keeps its status. */
    private static List<DomainEvent> transition(GoalStatus from, GoalDispositionRecorded disposition) {
        var to = disposition.kind().resultingStatus();
        if (to == from) return List.of(disposition);
        var id = disposition.goalId();
        var reason = disposition.rationale();
        DomainEvent moved = switch (to) {
            case ACTIVE -> new GoalActivated(id, reason);
            case FAILED -> new GoalFailed(id, Set.of(), reason);
            case SUBSUMED -> new GoalSubsumed(id, reason);
            default -> throw new IllegalStateException("No disposition leads to " + to);
        };
        return List.of(disposition, moved);
    }

    private static KernelDecision fulfill(FulfillGoal command, KernelSnapshot snapshot, DecisionContext context) {
        var goal = snapshot.goals().get(command.goalId());
        if (goal == null) return Rejected.of(RejectionCode.GOAL_NOT_FOUND);
        // Assessments survive an abandonment, so without this a failed goal could close on its old evidence.
        if (!GoalLifecycle.permits(goal.status(), GoalStatus.FULFILLED)) return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        if (snapshot.integrations().values().stream().anyMatch(integration -> switch (integration.status()) {
            case IN_PROGRESS, RECOVERY_REQUIRED, APPLIED -> true;
            default -> false;
        })) return Rejected.of(RejectionCode.PENDING_INTEGRATIONS);
        var report = new GoalCompletionEvaluator(GoalCommandHandlers::trusted).evaluate(goal, command.evidence(), snapshot);
        if (!report.canComplete()) return Rejected.of(RejectionCode.GOAL_CRITERIA_NOT_SATISFIED,
                "Blockers: " + report.blockers() + "; criteria awaiting current evidence: " + report.unsatisfiedCriteria());
        var assessments = snapshot.assessments().stream().filter(a -> a.goalId().equals(goal.id()))
                .filter(a -> goal.requiredCriteria().stream().anyMatch(c -> c.id().equals(a.criterionId())
                        && trusted(a, c, command.evidence(), snapshot)))
                .map(CriterionAssessment::assessmentId).collect(Collectors.toUnmodifiableSet());
        return Accepted.of(new GoalFulfilled(new GoalFulfillment(goal.id(), context.actor(),
                Set.copyOf(report.satisfiedCriteria()), assessments, command.evidence(), context.evaluatedPolicies(),
                command.rationale(), context.decisionTime())));
    }

    public static boolean applicable(CriterionAssessment assessment, CompletionCriterion criterion, KernelSnapshot snapshot) {
        return criterion.specification().digest().value().equals(assessment.criterionSpecificationDigest())
                && snapshot.artifacts().values().stream().filter(artifact -> artifact.currentVersion().isPresent()).count()
                == assessment.evaluatedVersions().size()
                && assessment.evaluatedVersions().entrySet().stream().allMatch(entry -> snapshot.isCurrentVersion(entry.getKey(), entry.getValue()));
    }

    private static boolean trusted(CriterionAssessment assessment, CompletionCriterion criterion,
                                   Set<com.walpro.autobuilder.kernel.domain.evidence.EvidenceId> submitted, KernelSnapshot snapshot) {
        return applicable(assessment, criterion, snapshot) && !assessment.supportingEvidence().isEmpty()
                && submitted.containsAll(assessment.supportingEvidence())
                && assessment.supportingEvidence().stream().map(snapshot.evidence()::get).allMatch(evidence ->
                evidence != null && criterion.evidenceRequirement().acceptedTypes().contains(evidence.type())
                        && new EvidenceSubject.GoalSubject(assessment.goalId()).equals(evidence.subject())
                        && evidence.evaluatedVersions().equals(assessment.evaluatedVersions())
                        && (!criterion.evidenceRequirement().independentVerificationRequired()
                        || snapshot.verifications().stream().anyMatch(verification ->
                        verification.evidenceId().equals(evidence.id()) && verification.status() == VerificationStatus.VERIFIED
                                && !verification.verifiedBy().equals(evidence.producer())
                                && verification.verifiedPayloadDigest().equals(evidence.payload().digest()))));
    }

    @FunctionalInterface
    private interface Decision<C extends KernelCommand> {
        KernelDecision decide(C command, KernelSnapshot snapshot, DecisionContext context);
    }

    private static <C extends KernelCommand> CommandHandler<C> handler(Class<C> type, Decision<C> decision) {
        return new CommandHandler<C>() {
            public Class<C> commandType() { return type; }

            public KernelDecision handle(C command, KernelSnapshot snapshot, DecisionContext context) {
                return decision.decide(command, snapshot, context);
            }
        };
    }
}
