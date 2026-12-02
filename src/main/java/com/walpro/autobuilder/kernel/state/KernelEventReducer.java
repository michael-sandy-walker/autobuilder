package com.walpro.autobuilder.kernel.state;

import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Projects the events emitted by the executable kernel handlers. */
public final class KernelEventReducer {

    public KernelSnapshot apply(KernelSnapshot snapshot, EventEnvelope event) {
        if (event.sequence() != snapshot.revision() + 1 || event.schemaVersion() != 1) {
            throw new IllegalStateException("Unsupported event sequence or schema at " + event.sequence());
        }
        if (!event.eventType().equals(event.payload().getClass().getSimpleName())) {
            throw new IllegalStateException("Event type does not match its payload");
        }

        Map<GoalId, Goal> goals = snapshot.goals();
        Map<MutationId, Mutation> mutations = snapshot.mutations();
        switch (event.payload()) {
            case GoalCreated created -> {
                goals = new HashMap<>(goals);
                if (goals.putIfAbsent(created.goal().id(), created.goal()) != null) {
                    throw new IllegalStateException("Goal already exists");
                }
            }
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
            default -> throw new IllegalStateException("Unsupported event " + event.eventType());
        }

        return new KernelSnapshot(
                event.sequence(), goals, snapshot.goalRelationships(), snapshot.artifacts(),
                mutations, snapshot.evidence(), snapshot.verifications(), snapshot.assessments(),
                snapshot.integrations(), snapshot.reservations(), snapshot.capabilities(),
                snapshot.attempts(), snapshot.actors(), snapshot.authorityGrants(), snapshot.activePolicies()
        );
    }
}
