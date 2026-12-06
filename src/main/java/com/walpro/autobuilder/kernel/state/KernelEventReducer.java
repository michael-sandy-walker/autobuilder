package com.walpro.autobuilder.kernel.state;

import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.integration.ArtifactReservation;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.domain.integration.VerifiedExecutionReceipt;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeDeferred;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeRejected;
import com.walpro.autobuilder.kernel.event.mutation.LegacyLiveChangeObserved;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergePublished;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactType;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.goal.GoalDefinitionChanged;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.event.goal.GoalFulfilled;
import com.walpro.autobuilder.kernel.event.goal.GoalActivated;
import com.walpro.autobuilder.kernel.event.goal.GoalFailed;
import com.walpro.autobuilder.kernel.event.goal.GoalSubsumed;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessed;
import com.walpro.autobuilder.kernel.event.goal.CriterionAssessmentSuperseded;
import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityStatus;
import com.walpro.autobuilder.kernel.domain.capability.RegisteredCapability;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRegistered;
import com.walpro.autobuilder.kernel.event.capability.CapabilityCertified;
import com.walpro.autobuilder.kernel.event.capability.CapabilityPromoted;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRevoked;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.event.execution.ExecutionRequested;
import com.walpro.autobuilder.kernel.event.execution.ExecutionStarted;
import com.walpro.autobuilder.kernel.event.execution.ExecutionCompleted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationStarted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationCompleted;
import com.walpro.autobuilder.kernel.event.integration.IntegrationFailed;
import com.walpro.autobuilder.kernel.event.integration.IntegrationRecovered;
import com.walpro.autobuilder.kernel.event.integration.IntegrationVerified;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.util.Set;

/** Projects the events emitted by the executable kernel handlers. */
public final class KernelEventReducer {

    public KernelSnapshot apply(KernelSnapshot snapshot, EventEnvelope event) {
        event.requireSupportedSchema();
        if (event.sequence() != snapshot.revision() + 1) {
            throw new IllegalStateException("Event sequence " + event.sequence() + " does not follow revision "
                    + snapshot.revision());
        }
        if (!event.eventType().equals(event.payload().getClass().getSimpleName())) {
            throw new IllegalStateException("Event type does not match its payload");
        }

        Map<GoalId, Goal> goals = snapshot.goals();
        Map<MutationId, Mutation> mutations = snapshot.mutations();
        Map<IntegrationId, Integration> integrations = snapshot.integrations();
        Map<ArtifactId, ArtifactReservation> reservations = snapshot.reservations();
        switch (event.payload()) {
            case CapabilityRegistered registered -> {
                return withCapability(snapshot, event.sequence(), registered.capability());
            }
            case CapabilityCertified certified -> {
                var previous = snapshot.capabilities().get(certified.certification().capability());
                return withCapability(snapshot, event.sequence(), previous.certified(certified.certification()));
            }
            case CapabilityPromoted promoted -> {
                var previous = snapshot.capabilities().get(promoted.promotion().capability());
                return withCapability(snapshot, event.sequence(), previous.withStatus(CapabilityStatus.ACTIVE));
            }
            case CapabilityRevoked revoked -> {
                var previous = snapshot.capabilities().get(revoked.capability());
                return withCapability(snapshot, event.sequence(), previous.withStatus(CapabilityStatus.REVOKED));
            }
            case ExecutionRequested requested -> {
                return withAttempt(snapshot, event.sequence(), requested.attempt());
            }
            case ExecutionStarted started -> {
                var previous = snapshot.attempts().get(started.attemptId());
                return withAttempt(snapshot, event.sequence(), new ExecutionAttempt(previous.id(), previous.parentAttemptId(),
                        previous.goalId(), previous.capability(), previous.executor(), ExecutionStatus.RUNNING,
                        previous.requestedAt(), Optional.of(event.occurredAt()), Optional.empty()));
            }
            case ExecutionCompleted completed -> {
                var previous = snapshot.attempts().get(completed.attemptId());
                return withAttempt(snapshot, event.sequence(), new ExecutionAttempt(previous.id(), previous.parentAttemptId(),
                        previous.goalId(), previous.capability(), previous.executor(), completed.resultingStatus(),
                        previous.requestedAt(), previous.startedAt(), Optional.of(event.occurredAt())));
            }
            case ProjectBootstrapped bootstrapped -> {
                if (snapshot.revision() != 0 || !goals.isEmpty()) {
                    throw new IllegalStateException("Project bootstrap must be the first event of an empty journal");
                }
                var root = bootstrapped.rootGoal();
                goals = Map.of(root.id(), root);
            }
            case LegacyStateImported imported -> {
                return importLegacyState(snapshot, event.sequence(), imported);
            }
            case LegacyMergeDeferred deferred -> {
                for (var id : deferred.candidates()) {
                    var mutation = mutations.get(id);
                    if (mutation == null || mutation.status() != MutationStatus.ACCEPTED) {
                        throw new IllegalStateException("Deferred merge names a candidate that is not accepted");
                    }
                }
            }
            case LegacyMergeRejected rejected -> {
                mutations = new HashMap<>(mutations);
                for (var id : rejected.contributors()) {
                    var mutation = mutations.get(id);
                    if (mutation == null || mutation.status() != MutationStatus.ACCEPTED) {
                        throw new IllegalStateException("Rejected staged merge has no matching accepted contributor");
                    }
                    mutations.put(id, mutation.withStatus(MutationStatus.REJECTED));
                }
            }
            case LegacyLiveChangeObserved observed -> {
                requireCurrentAndUnreserved(observed.changes(), snapshot);
                return withState(snapshot, event.sequence(), goals, applyChanges(snapshot.artifacts(), observed.changes()),
                        mutations, integrations, reservations);
            }
            case LegacyMergePublished published -> {
                requireCurrentAndUnreserved(published.changes(), snapshot);
                var matched = new HashMap<>(mutations);
                for (var id : published.matchedMutations().values()) {
                    var mutation = matched.get(id);
                    if (mutation == null || mutation.status() != MutationStatus.ACCEPTED) {
                        throw new IllegalStateException("Legacy publication has no matching accepted contributor");
                    }
                    matched.put(id, mutation.withStatus(MutationStatus.APPLIED));
                }
                return withState(snapshot, event.sequence(), goals, applyChanges(snapshot.artifacts(), published.changes()),
                        matched, integrations, reservations);
            }
            case MutationEvaluationObserved observed -> {
                return observeEvaluation(snapshot, event.sequence(), observed);
            }
            case EvidenceRecorded recorded -> {
                var evidence = new HashMap<>(snapshot.evidence());
                if (evidence.putIfAbsent(recorded.evidence().id(), recorded.evidence()) != null) {
                    throw new IllegalStateException("Evidence already exists");
                }
                return new KernelSnapshot(event.sequence(), goals, snapshot.goalRelationships(), snapshot.artifacts(),
                        mutations, evidence, snapshot.verifications(), snapshot.assessments(), integrations, reservations,
                        snapshot.capabilities(), snapshot.attempts(), snapshot.actors(), snapshot.authorityGrants(),
                        snapshot.activePolicies());
            }
            case ActorRegistered registered -> {
                var actors = new HashMap<>(snapshot.actors());
                if (actors.putIfAbsent(registered.actor().id(), registered.actor()) != null) {
                    throw new IllegalStateException("Actor already exists");
                }
                return withAuthority(snapshot, event.sequence(), actors, snapshot.authorityGrants());
            }
            case AuthorityGranted granted -> {
                var grants = new HashMap<>(snapshot.authorityGrants());
                if (!snapshot.actors().containsKey(granted.grant().actor())
                        || grants.putIfAbsent(granted.grant().id(), granted.grant()) != null) {
                    throw new IllegalStateException("Authority grant has no actor or already exists");
                }
                return withAuthority(snapshot, event.sequence(), snapshot.actors(), grants);
            }
            case GoalCreated created -> {
                goals = new HashMap<>(goals);
                if (goals.putIfAbsent(created.goal().id(), created.goal()) != null) {
                    throw new IllegalStateException("Goal already exists");
                }
            }
            case GoalDefinitionChanged defined -> {
                var goal = defined.goal();
                var definitions = new HashMap<>(goals);
                var previous = definitions.put(goal.id(), goal);
                var relations = new HashSet<>(snapshot.goalRelationships());
                relations.removeIf(r -> r.target().equals(goal.id()) && (r.type() == GoalRelationshipType.REQUIRED_SUBGOAL
                        || r.type() == GoalRelationshipType.OPTIONAL_SUBGOAL));
                relations.addAll(defined.relationships());
                var assessments = snapshot.assessments().stream().filter(a -> !a.goalId().equals(goal.id())
                        || previous != null && previous.specification().equals(goal.specification())
                        && goal.completionCriteria().stream().anyMatch(c -> c.id().equals(a.criterionId())
                        && c.specification().digest().value().equals(a.criterionSpecificationDigest()))).toList();
                return withGoals(snapshot, event.sequence(), definitions, relations, assessments);
            }
            case CriterionAssessed assessed -> {
                var assessments = new ArrayList<>(snapshot.assessments());
                assessments.add(assessed.assessment());
                return withGoals(snapshot, event.sequence(), goals, snapshot.goalRelationships(), assessments);
            }
            case CriterionAssessmentSuperseded superseded -> {
                var assessments = new ArrayList<>(snapshot.assessments());
                if (!assessments.removeIf(a -> a.assessmentId().equals(superseded.previousAssessmentId()))) {
                    throw new IllegalStateException("Superseded assessment is not current");
                }
                assessments.add(superseded.replacement());
                return withGoals(snapshot, event.sequence(), goals, snapshot.goalRelationships(), assessments);
            }
            case GoalFulfilled fulfilled -> {
                goals = new HashMap<>(goals);
                var id = fulfilled.fulfillment().goalId();
                goals.compute(id, (ignored, goal) -> goal.withStatus(GoalStatus.FULFILLED));
            }
            case GoalDispositionRecorded disposition -> {
                return disposeGoal(snapshot, event.sequence(), disposition);
            }
            case GoalActivated activated -> goals = withStatus(goals, activated.goalId(), GoalStatus.ACTIVE);
            case GoalFailed failed -> goals = withStatus(goals, failed.goalId(), GoalStatus.FAILED);
            case GoalSubsumed subsumed -> goals = withStatus(goals, subsumed.goalId(), GoalStatus.SUBSUMED);
            case MutationProposed proposed -> {
                mutations = new HashMap<>(mutations);
                var proposal = proposed.proposal();
                var mutation = new Mutation(proposal, MutationStatus.PROPOSED, Optional.empty());
                if (mutations.putIfAbsent(proposal.id(), mutation) != null) {
                    throw new IllegalStateException("Mutation already exists");
                }
            }
            case MutationAccepted accepted -> {
                var mutation = mutations.get(accepted.mutationId());
                if (mutation == null || mutation.status() != MutationStatus.PROPOSED) {
                    throw new IllegalStateException("Mutation is no longer proposed");
                }
                mutations = new HashMap<>(mutations);
                mutations.put(accepted.mutationId(), mutation.accepted(accepted.acceptance()));
            }
            case IntegrationStarted started -> {
                var integration = started.integration();
                integrations = new HashMap<>(integrations);
                if (integrations.putIfAbsent(integration.id(), integration) != null) {
                    throw new IllegalStateException("Integration already exists");
                }
                reservations = new HashMap<>(reservations);
                for (var reservation : integration.reservations()) {
                    if (reservations.putIfAbsent(reservation.artifactId(), reservation) != null) {
                        throw new IllegalStateException("Artifact is already reserved");
                    }
                }
                mutations = new HashMap<>(mutations);
                for (var id : integration.proposal().contributors()) {
                    var mutation = mutations.get(id);
                    if (mutation == null || mutation.status() != MutationStatus.ACCEPTED) {
                        throw new IllegalStateException("Integration contributor is no longer accepted");
                    }
                    mutations.put(id, mutation.withStatus(MutationStatus.INTEGRATING));
                }
            }
            case IntegrationFailed failed -> {
                var integration = requireIntegration(snapshot, failed.failure().integrationId(), IntegrationStatus.IN_PROGRESS);
                integrations = new HashMap<>(integrations);
                integrations.put(integration.id(), integration.requiringRecovery());
                mutations = updateContributors(mutations, integration, MutationStatus.RECOVERY_REQUIRED);
            }
            case IntegrationCompleted completed -> {
                return resolveIntegration(snapshot, event.sequence(), completed.proof(), false);
            }
            case IntegrationRecovered recovered -> {
                return resolveIntegration(snapshot, event.sequence(), recovered.proof(), true);
            }
            case IntegrationVerified verified -> {
                var proof = verified.verification();
                var integration = requireIntegration(snapshot, proof.integrationId(), IntegrationStatus.APPLIED);
                integrations = new HashMap<>(integrations);
                integrations.put(integration.id(), integration.verified(proof));
                mutations = updateContributors(mutations, integration, MutationStatus.VERIFIED);
            }
            default -> throw new IllegalStateException("Unsupported event " + event.eventType());
        }

        return withState(snapshot, event.sequence(), goals, snapshot.artifacts(), mutations, integrations, reservations);
    }

    private KernelSnapshot withAttempt(KernelSnapshot snapshot, long revision, ExecutionAttempt attempt) {
        var attempts = new HashMap<>(snapshot.attempts());
        attempts.put(attempt.id(), attempt);
        return new KernelSnapshot(revision, snapshot.goals(), snapshot.goalRelationships(), snapshot.artifacts(),
                snapshot.mutations(), snapshot.evidence(), snapshot.verifications(), snapshot.assessments(), snapshot.integrations(),
                snapshot.reservations(), snapshot.capabilities(), attempts, snapshot.actors(),
                snapshot.authorityGrants(), snapshot.activePolicies());
    }

    private KernelSnapshot withCapability(KernelSnapshot snapshot, long revision, RegisteredCapability capability) {
        var capabilities = new HashMap<>(snapshot.capabilities());
        capabilities.put(capability.descriptor().reference(), capability);
        return new KernelSnapshot(revision, snapshot.goals(), snapshot.goalRelationships(), snapshot.artifacts(),
                snapshot.mutations(), snapshot.evidence(), snapshot.verifications(), snapshot.assessments(), snapshot.integrations(),
                snapshot.reservations(), capabilities, snapshot.attempts(), snapshot.actors(),
                snapshot.authorityGrants(), snapshot.activePolicies());
    }

    private static Map<GoalId, Goal> withStatus(Map<GoalId, Goal> goals, GoalId id, GoalStatus status) {
        var changed = new HashMap<>(goals);
        changed.compute(id, (ignored, goal) -> {
            if (goal == null) throw new IllegalStateException("Status change for an unknown goal");
            return goal.withStatus(status);
        });
        return changed;
    }

    private KernelSnapshot disposeGoal(KernelSnapshot snapshot, long revision, GoalDispositionRecorded disposition) {
        var goals = new HashMap<>(snapshot.goals());
        var goal = goals.get(disposition.goalId());
        var relationships = new HashSet<>(snapshot.goalRelationships());
        var assessments = snapshot.assessments();
        switch (disposition.kind()) {
            case DELEGATED, GRADUATED -> disposition.followUp().forEach(id ->
                    relationships.add(new GoalRelationship(goal.id(), id, GoalRelationshipType.REFINES)));
            case REOPENED, REGROUNDED ->
                    assessments = assessments.stream().filter(a -> !a.goalId().equals(goal.id())).toList();
            case SUBSUMED, ABANDONED -> { }
        }
        return withGoals(snapshot, revision, goals, relationships, assessments);
    }

    private KernelSnapshot withGoals(KernelSnapshot snapshot, long revision, Map<GoalId, Goal> goals,
                                     Set<GoalRelationship> relationships, List<CriterionAssessment> assessments) {
        return new KernelSnapshot(revision, goals, relationships, snapshot.artifacts(), snapshot.mutations(),
                snapshot.evidence(), snapshot.verifications(), assessments, snapshot.integrations(), snapshot.reservations(),
                snapshot.capabilities(), snapshot.attempts(), snapshot.actors(), snapshot.authorityGrants(), snapshot.activePolicies());
    }

    private KernelSnapshot observeEvaluation(KernelSnapshot snapshot, long revision, MutationEvaluationObserved observed) {
        var proposal = observed.proposal();
        var attempt = observed.attempt();
        if (!proposal.attemptId().equals(attempt.id()) || !proposal.goalId().equals(attempt.goalId())
                || !proposal.proposer().equals(attempt.executor())) {
            throw new IllegalStateException("Evaluation attempt does not match the observed proposal");
        }
        var attempts = new HashMap<>(snapshot.attempts());
        var previousAttempt = attempts.putIfAbsent(attempt.id(), attempt);
        if (previousAttempt != null && !previousAttempt.goalId().equals(attempt.goalId())) {
            throw new IllegalStateException("Observed attempt belongs to another goal");
        }
        var mutations = new HashMap<>(snapshot.mutations());
        var previous = mutations.putIfAbsent(proposal.id(), new Mutation(proposal, MutationStatus.PROPOSED, Optional.empty()));
        if (previous != null && (!previous.proposal().changeSet().equals(proposal.changeSet())
                || !previous.proposal().attemptId().equals(proposal.attemptId())
                || !previous.goalId().equals(proposal.goalId()))) {
            throw new IllegalStateException("Observed candidate identity has conflicting inputs");
        }
        var evidence = new HashMap<>(snapshot.evidence());
        if (evidence.putIfAbsent(observed.evidence().id(), observed.evidence()) != null) {
            throw new IllegalStateException("Evaluation evidence already exists");
        }
        return new KernelSnapshot(revision, snapshot.goals(), snapshot.goalRelationships(), snapshot.artifacts(),
                mutations, evidence, snapshot.verifications(), snapshot.assessments(), snapshot.integrations(),
                snapshot.reservations(), snapshot.capabilities(), attempts, snapshot.actors(),
                snapshot.authorityGrants(), snapshot.activePolicies());
    }

    private KernelSnapshot withAuthority(KernelSnapshot snapshot, long revision,
            Map<com.walpro.autobuilder.kernel.domain.authority.ActorId, com.walpro.autobuilder.kernel.domain.authority.Actor> actors,
            Map<com.walpro.autobuilder.kernel.domain.authority.GrantId, com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant> grants) {
        return new KernelSnapshot(revision, snapshot.goals(), snapshot.goalRelationships(), snapshot.artifacts(),
                snapshot.mutations(), snapshot.evidence(), snapshot.verifications(), snapshot.assessments(),
                snapshot.integrations(), snapshot.reservations(), snapshot.capabilities(), snapshot.attempts(), actors,
                grants, snapshot.activePolicies());
    }

    private KernelSnapshot importLegacyState(KernelSnapshot snapshot, long revision, LegacyStateImported imported) {
        var goals = new HashMap<>(snapshot.goals());
        imported.goals().forEach(goal -> goals.putIfAbsent(goal.id(), goal));
        var relationships = new HashSet<>(snapshot.goalRelationships());
        relationships.addAll(imported.relationships());
        var artifacts = new HashMap<>(snapshot.artifacts());
        var fileType = new ArtifactType("autobuilder", "project-file", 1);
        imported.baseline().forEach((path, baseline) -> {
            var ref = baseline.reference();
            artifacts.putIfAbsent(ref.id(), new Artifact(ref.id(), fileType, path, Optional.of(ref.version()), Map.of()));
        });
        var attempts = new HashMap<>(snapshot.attempts());
        imported.attempts().forEach(attempt -> attempts.putIfAbsent(attempt.id(), attempt));
        var mutations = new HashMap<>(snapshot.mutations());
        imported.proposals().forEach(proposal -> mutations.putIfAbsent(proposal.id(),
                new Mutation(proposal, MutationStatus.PROPOSED, Optional.empty())));
        var evidence = new HashMap<>(snapshot.evidence());
        imported.evidence().forEach(observation -> evidence.putIfAbsent(observation.id(), observation));
        return new KernelSnapshot(revision, goals, relationships, artifacts, mutations, evidence,
                snapshot.verifications(), snapshot.assessments(), snapshot.integrations(), snapshot.reservations(),
                snapshot.capabilities(), attempts, snapshot.actors(), snapshot.authorityGrants(), snapshot.activePolicies());
    }

    private KernelSnapshot resolveIntegration(
            KernelSnapshot snapshot, long revision, VerifiedExecutionReceipt proof, boolean restored
    ) {
        var integration = requireIntegration(snapshot, proof.receipt().integrationId(),
                restored ? IntegrationStatus.RECOVERY_REQUIRED : IntegrationStatus.IN_PROGRESS);
        var integrations = new HashMap<>(snapshot.integrations());
        integrations.put(integration.id(), integration.resolved(
                restored ? IntegrationStatus.ABORTED : IntegrationStatus.APPLIED, proof));
        var reservations = new HashMap<>(snapshot.reservations());
        for (var reservation : integration.reservations()) {
            if (!reservations.remove(reservation.artifactId(), reservation)) {
                throw new IllegalStateException("Integration no longer holds the reservation");
            }
        }

        var artifacts = restored ? snapshot.artifacts()
                : applyChanges(snapshot.artifacts(), integration.proposal().changes());
        var mutations = updateContributors(snapshot.mutations(), integration,
                restored ? MutationStatus.ACCEPTED : MutationStatus.APPLIED);

        return withState(snapshot, revision, snapshot.goals(), artifacts, mutations, integrations, reservations);
    }

    private Integration requireIntegration(KernelSnapshot snapshot, IntegrationId id, IntegrationStatus status) {
        var integration = snapshot.integrations().get(id);
        if (integration == null || integration.status() != status) {
            throw new IllegalStateException("Integration is missing or has an unexpected status: " + id);
        }
        return integration;
    }

    private Map<MutationId, Mutation> updateContributors(
            Map<MutationId, Mutation> previous, Integration integration, MutationStatus status
    ) {
        var mutations = new HashMap<>(previous);
        for (var id : integration.proposal().contributors()) {
            var mutation = mutations.get(id);
            if (mutation == null) {
                throw new IllegalStateException("Unknown integration contributor " + id);
            }
            mutations.put(id, mutation.withStatus(status));
        }
        return mutations;
    }

    private static void requireCurrentAndUnreserved(ArtifactChangeSet changes, KernelSnapshot snapshot) {
        if (!ArtifactBaseVersions.validate(changes.changes(), snapshot).isEmpty()
                || changes.changes().stream().anyMatch(change -> snapshot.isReserved(change.artifactId()))) {
            throw new IllegalStateException("Legacy live change has stale or reserved artifacts");
        }
    }

    private Map<ArtifactId, Artifact> applyChanges(Map<ArtifactId, Artifact> current, ArtifactChangeSet changes) {
        var artifacts = new HashMap<>(current);
        for (var change : changes.changes()) {
            switch (change) {
                case ArtifactCreation creation -> artifacts.put(change.artifactId(),
                        creation.artifact().withVersion(creation.candidate().reference().version()));
                case ArtifactModification modification -> artifacts.put(change.artifactId(),
                        artifacts.get(change.artifactId()).withVersion(modification.candidate().reference().version()));
                case ArtifactDeletion deletion -> artifacts.remove(deletion.artifactId());
            }
        }
        return artifacts;
    }

    private KernelSnapshot withState(
            KernelSnapshot snapshot, long revision, Map<GoalId, Goal> goals, Map<ArtifactId, Artifact> artifacts,
            Map<MutationId, Mutation> mutations, Map<IntegrationId, Integration> integrations,
            Map<ArtifactId, ArtifactReservation> reservations
    ) {
        return new KernelSnapshot(
                revision, goals, snapshot.goalRelationships(), artifacts,
                mutations, snapshot.evidence(), snapshot.verifications(), snapshot.assessments(),
                integrations, reservations, snapshot.capabilities(),
                snapshot.attempts(), snapshot.actors(), snapshot.authorityGrants(), snapshot.activePolicies()
        );
    }
}
