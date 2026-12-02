package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.policy.PolicyDecision;
import com.walpro.autobuilder.kernel.domain.policy.PolicyEngine;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.kernel.persistence.EventJournal;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Synchronous entry point for trusted runtime callers submitting commands. */
public final class KernelSubmissionService {

    private final EventJournal journal;
    private final KernelEventReducer reducer = new KernelEventReducer();
    private final ReplayingStateRepository state;
    private final AuthorityVerifier authorityVerifier;
    private final InvariantEngine invariants;
    private final PolicyEngine policies;
    private final Map<Class<? extends KernelCommand>, CommandHandler<?>> handlers;

    public KernelSubmissionService(
            KernelSnapshot seed,
            EventJournal journal,
            AuthorityVerifier authorityVerifier,
            InvariantEngine invariants,
            PolicyEngine policies,
            Collection<CommandHandler<?>> handlers
    ) {
        this.journal = journal;
        this.state = new ReplayingStateRepository(seed, journal, reducer);
        this.authorityVerifier = authorityVerifier;
        this.invariants = invariants;
        this.policies = policies;
        Map<Class<? extends KernelCommand>, CommandHandler<?>> registry = new HashMap<>();
        for (var handler : handlers) {
            if (registry.putIfAbsent(handler.commandType(), handler) != null) {
                throw new IllegalArgumentException("Duplicate handler for " + handler.commandType().getName());
            }
        }
        this.handlers = Map.copyOf(registry);
    }

    public KernelSnapshot snapshot() {
        return state.load();
    }

    /**
     * The caller supplies authority from the authenticated runtime and reuses a
     * command ID only when retrying the same request.
     */
    public SubmissionResult submit(KernelCommand command, AuthorityContext authority) {
        var metadata = command.metadata();
        var previous = journal.findCommand(metadata.commandId());
        if (previous.isPresent()) {
            return duplicate(previous.get(), authority);
        }

        var snapshot = state.load();
        if (metadata.expectedRevision() != snapshot.revision()) {
            // A retry can race the original commit between lookup and replay.
            return journal.findCommand(metadata.commandId())
                    .<SubmissionResult>map(result -> duplicate(result, authority))
                    .orElseGet(() -> denied(RejectionCode.CONCURRENT_MODIFICATION));
        }

        var handler = handlers.get(command.getClass());
        if (handler == null) {
            return denied(RejectionCode.UNKNOWN_COMMAND);
        }
        var forbidden = authorityVerifier.verify(command, snapshot, authority);
        if (forbidden.isPresent()) {
            return new SubmissionResult.Denied(forbidden.get());
        }
        var invalid = invariants.validate(command, snapshot);
        if (invalid.isPresent()) {
            return new SubmissionResult.Denied(invalid.get());
        }
        var policy = policies.evaluate(command, snapshot, authority);
        if (!policy.violations().isEmpty()) {
            return new SubmissionResult.Denied(new Rejected(policy.violations()));
        }
        if (policy.outcomes().values().stream().anyMatch(PolicyDecision.Denied.class::isInstance)) {
            return denied(RejectionCode.POLICY_VIOLATION);
        }

        var decision = handler.dispatch(command, snapshot, new DecisionContext(
                authority.actor(), authority.decisionTime(), policy.evaluatedPolicies()
        ));
        if (decision instanceof Rejected rejected) {
            return new SubmissionResult.Denied(rejected);
        }
        var payloads = ((Accepted) decision).events();
        if (payloads.isEmpty()) {
            throw new IllegalStateException("Accepted commands must emit at least one event");
        }
        var events = new ArrayList<EventEnvelope>(payloads.size());
        for (var payload : payloads) {
            var envelope = new EventEnvelope(
                    EventId.random(), metadata.commandId(), metadata.correlationId(),
                    Optional.ofNullable(metadata.causationId()).map(EventId::new),
                    snapshot.revision() + 1, 1, payload.getClass().getSimpleName(),
                    authority.actor(), authority.decisionTime(), payload
            );
            snapshot = reducer.apply(snapshot, envelope);
            events.add(envelope);
        }

        return switch (journal.appendAtomically(metadata.commandId(), metadata.expectedRevision(), events)) {
            case CommitResult.Committed committed ->
                    new SubmissionResult.Committed(committed.resultingRevision(), committed.events(), false);
            case CommitResult.Duplicate duplicate -> duplicate(duplicate, authority);
            case CommitResult.Conflict ignored -> denied(RejectionCode.CONCURRENT_MODIFICATION);
        };
    }

    private SubmissionResult duplicate(CommitResult.Duplicate duplicate, AuthorityContext authority) {
        if (!duplicate.originalEvents().getFirst().actor().equals(authority.actor())) {
            return denied(RejectionCode.INSUFFICIENT_AUTHORITY);
        }
        return new SubmissionResult.Committed(duplicate.originalRevision(), duplicate.originalEvents(), true);
    }

    private SubmissionResult.Denied denied(RejectionCode code) {
        return new SubmissionResult.Denied(Rejected.of(code));
    }
}
