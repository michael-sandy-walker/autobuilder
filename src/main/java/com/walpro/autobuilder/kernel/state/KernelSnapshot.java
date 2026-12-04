package com.walpro.autobuilder.kernel.state;

import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.integration.*;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.execution.*;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.policy.*;

import java.util.*;

/**
 * Revisioned read view shared by authority checks, invariants, policies and handlers.
 * Completion queries connect required goal relationships and integrations back to
 * the goal being assessed. The replay repository reconstructs this view.
 */
public record KernelSnapshot(
        long revision,

        Map<GoalId, Goal> goals,
        Set<GoalRelationship> goalRelationships,

        Map<ArtifactId, Artifact> artifacts,
        Map<MutationId, Mutation> mutations,

        Map<EvidenceId, Evidence> evidence,
        List<EvidenceVerification> verifications,
        List<CriterionAssessment> assessments,

        Map<IntegrationId, Integration> integrations,
        Map<ArtifactId, ArtifactReservation> reservations,

        Map<CapabilityReference, RegisteredCapability>
        capabilities,

        Map<ExecutionAttemptId, ExecutionAttempt> attempts,

        Map<ActorId, Actor> actors,
        Map<GrantId, AuthorityGrant> authorityGrants,

        Set<PolicyReference> activePolicies
) {

    public KernelSnapshot {
        goals = Map.copyOf(goals);

        goalRelationships =
                Set.copyOf(goalRelationships);

        artifacts = Map.copyOf(artifacts);
        mutations = Map.copyOf(mutations);

        evidence = Map.copyOf(evidence);
        verifications = List.copyOf(verifications);
        assessments = List.copyOf(assessments);

        integrations = Map.copyOf(integrations);
        reservations = Map.copyOf(reservations);

        capabilities = Map.copyOf(capabilities);
        attempts = Map.copyOf(attempts);

        actors = Map.copyOf(actors);
        authorityGrants = Map.copyOf(authorityGrants);

        activePolicies = Set.copyOf(activePolicies);
    }

    public static KernelSnapshot empty() {
        return new KernelSnapshot(0, Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of(),
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Set.of());
    }

    public Optional<Goal> findGoal(GoalId id) {
        return Optional.ofNullable(goals.get(id));
    }

    public Optional<Mutation> findMutation(
            MutationId id
    ) {
        return Optional.ofNullable(mutations.get(id));
    }

    public Optional<Evidence> findEvidence(
            EvidenceId id
    ) {
        return Optional.ofNullable(evidence.get(id));
    }

    public Optional<Integration> findIntegration(
            IntegrationId id
    ) {
        return Optional.ofNullable(integrations.get(id));
    }

    public boolean containsGoal(GoalId id) {
        return goals.containsKey(id);
    }

    public boolean containsMutation(MutationId id) {
        return mutations.containsKey(id);
    }

    public boolean containsEvidence(EvidenceId id) {
        return evidence.containsKey(id);
    }

    public boolean isGoalActive(GoalId id) {
        return findGoal(id)
                .map(goal ->
                        goal.status() == GoalStatus.ACTIVE
                )
                .orElse(false);
    }

    public Optional<ArtifactVersion> currentVersion(
            ArtifactId id
    ) {
        return Optional.ofNullable(artifacts.get(id))
                .flatMap(Artifact::currentVersion);
    }

    public boolean isCurrentVersion(
            ArtifactId id,
            ArtifactVersion expected
    ) {
        return currentVersion(id)
                .filter(expected::equals)
                .isPresent();
    }

    public boolean isReserved(ArtifactId id) {
        return reservations.containsKey(id);
    }

    public boolean isAttemptAssociatedWithGoal(
            ExecutionAttemptId attemptId,
            GoalId goalId
    ) {
        return Optional.ofNullable(
                        attempts.get(attemptId)
                )
                .map(ExecutionAttempt::goalId)
                .filter(goalId::equals)
                .isPresent();
    }

    public boolean hasIncompleteRequiredSubGoals(
            GoalId goalId
    ) {

        return goalRelationships.stream()
                .filter(r -> r.source().equals(goalId))
                .filter(r ->
                        r.type()
                                == GoalRelationshipType.REQUIRED_SUBGOAL
                )
                .anyMatch(r ->
                        findGoal(r.target())
                                .map(g ->
                                        g.status() != GoalStatus.FULFILLED && g.status() != GoalStatus.SUBSUMED
                                )
                                .orElse(true)
                );
    }

    public boolean hasPendingIntegrations(
            GoalId goalId
    ) {

        return integrations.values().stream()
                .filter(integration ->
                        integration.status()
                                == IntegrationStatus.IN_PROGRESS
                                || integration.status()
                                == IntegrationStatus.RECOVERY_REQUIRED
                                || integration.status() == IntegrationStatus.APPLIED
                )
                .flatMap(integration -> integration.proposal().contributors().stream())
                .anyMatch(id -> findMutation(id).map(Mutation::goalId).filter(goalId::equals).isPresent());
    }
}
