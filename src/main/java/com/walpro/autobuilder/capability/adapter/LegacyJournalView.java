package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.LegacyStateImported;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.event.goal.GoalDefinitionChanged;
import com.walpro.autobuilder.kernel.event.goal.GoalActivated;
import com.walpro.autobuilder.kernel.event.goal.GoalFailed;
import com.walpro.autobuilder.kernel.event.goal.GoalSubsumed;
import com.walpro.autobuilder.kernel.event.goal.GoalFulfilled;
import com.walpro.autobuilder.kernel.event.integration.IntegrationCompleted;
import com.walpro.autobuilder.kernel.event.mutation.LegacyLiveChangeObserved;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeDeferred;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergePublished;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One replay of the project journal, shared by the adapters that read it: the kernel state, plus what the state does
 * not keep -- the evaluation evidence, the revision of each acceptance, the merge attempts per candidate and the bytes
 * of each file's current revision.
 */
record LegacyJournalView(
        UUID projectId,
        GoalId rootGoalId,
        KernelSnapshot state,
        Map<EvidenceId, MutationEvaluationObserved> observations,
        Map<MutationId, Long> decisions,
        Map<MutationId, Integer> deferrals,
        Map<ArtifactId, ArtifactRevision> revisions,
        Map<GoalId, String> goalSources,
        Map<GoalId, GoalTransition> goalTransitions,
        boolean imported
) {
    LegacyJournalView {
        observations = Map.copyOf(observations);
        decisions = Map.copyOf(decisions);
        deferrals = Map.copyOf(deferrals);
        revisions = Map.copyOf(revisions);
        goalSources = Collections.unmodifiableMap(new LinkedHashMap<>(goalSources));
        goalTransitions = Map.copyOf(goalTransitions);
    }

    record GoalTransition(Instant at, String rationale) {}

    static LegacyJournalView replay(List<EventEnvelope> events) throws IOException {
        if (events.isEmpty() || !(events.getFirst().payload() instanceof ProjectBootstrapped bootstrap)) {
            throw new IOException("Project journal is missing its bootstrap");
        }
        var reducer = new KernelEventReducer();
        var state = KernelSnapshot.empty();
        var observations = new HashMap<EvidenceId, MutationEvaluationObserved>();
        var decisions = new HashMap<MutationId, Long>();
        var deferrals = new HashMap<MutationId, Integer>();
        var revisions = new HashMap<ArtifactId, ArtifactRevision>();
        var goalSources = new LinkedHashMap<GoalId, String>();
        var goalTransitions = new HashMap<GoalId, GoalTransition>();
        goalSources.put(bootstrap.rootGoal().id(), bootstrap.legacyRootGoalId());
        boolean imported = false;
        for (var event : events) {
            state = reducer.apply(state, event);
            switch (event.payload()) {
                case MutationEvaluationObserved observed -> observations.put(observed.evidence().id(), observed);
                case MutationAccepted accepted -> decisions.put(accepted.mutationId(), event.sequence());
                case LegacyMergeDeferred deferred -> deferred.candidates().forEach(id -> deferrals.merge(id, 1, Integer::sum));
                case LegacyStateImported initial -> {
                    imported = true;
                    initial.baseline().values().forEach(revision -> revisions.put(revision.reference().id(), revision));
                    initial.goalSources().forEach((source, id) -> goalSources.put(id, source));
                }
                case LegacyMergePublished published -> apply(revisions, published.changes());
                case LegacyLiveChangeObserved observed -> apply(revisions, observed.changes());
                case IntegrationCompleted completed -> apply(revisions, state.integrations()
                        .get(completed.proof().receipt().integrationId()).proposal().changes());
                case GoalDefinitionChanged definition -> goalSources.put(definition.goal().id(), definition.sourceReference());
                case GoalActivated activated -> goalTransitions.put(activated.goalId(),
                        new GoalTransition(event.occurredAt(), activated.reason()));
                case GoalFailed failed -> goalTransitions.put(failed.goalId(),
                        new GoalTransition(event.occurredAt(), failed.reason()));
                case GoalSubsumed subsumed -> goalTransitions.put(subsumed.goalId(),
                        new GoalTransition(event.occurredAt(), subsumed.reason()));
                case GoalFulfilled fulfilled -> goalTransitions.put(fulfilled.fulfillment().goalId(),
                        new GoalTransition(fulfilled.fulfillment().fulfilledAt(), fulfilled.fulfillment().summary()));
                default -> { }
            }
        }
        return new LegacyJournalView(bootstrap.projectId(), bootstrap.rootGoal().id(), state, observations, decisions, deferrals, revisions,
                goalSources, goalTransitions, imported);
    }

    /** Fails unless the journal belongs to {@code project}. */
    LegacyJournalView of(UUID project) throws IOException {
        if (!projectId.equals(project)) throw new IOException("Project journal belongs to another lineage");
        return this;
    }

    /** The current revision of each file, which only exists once the legacy tree was imported. */
    Map<ArtifactId, ArtifactRevision> publishedRevisions() throws IOException {
        if (!imported) throw new IOException("Project journal has no published baseline");
        return revisions;
    }

    private static void apply(Map<ArtifactId, ArtifactRevision> revisions, ArtifactChangeSet changes) {
        for (var change : changes.changes()) {
            switch (change) {
                case ArtifactCreation creation -> revisions.put(creation.artifactId(), creation.candidate());
                case ArtifactModification modification -> revisions.put(modification.artifactId(), modification.candidate());
                case ArtifactDeletion deletion -> revisions.remove(deletion.artifactId());
            }
        }
    }
}
