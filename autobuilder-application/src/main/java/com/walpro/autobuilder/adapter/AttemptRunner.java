package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Finish;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Start;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.authority.ResourceScope;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptorDigest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.RegisteredCapability;
import com.walpro.autobuilder.kernel.domain.capability.WriteScope;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityExecutionHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;

/**
 * Runs a call of a capability as an attempt in the project journal: started for a goal with a deadline and exactly the
 * writes it may make, finished with how it ended, also when it throws, is interrupted or the JVM dies during it.
 */
@Slf4j
@Component
public final class AttemptRunner implements CapabilityRunner {
    private static final String REASON = "adaptive-execution";

    private final ProjectKernel project;

    public AttemptRunner(ProjectKernel project) {
        this.project = project;
    }

    /** What happens during an attempt. */
    interface Work<T> {
        Ended<T> run(ExecutionContext attempt) throws IOException;
    }

    /** What an attempt came to: its value, its status and, in a few words, its result. */
    record Ended<T>(T value, ExecutionStatus status, String result) {}

    private record Started(ExecutionAttemptId id, ActorId orchestrator, Instant deadline) {}

    /**
     * Asks a capability that writes nothing. One the journal holds but does not allow to run is not asked. Where there
     * is nothing to record the call under -- no journal, a capability not installed in it, no active goal -- it is
     * asked all the same.
     */
    @Override
    public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope,
                                          Predicate<O> usable) {
        try {
            if (project.journal().readAfter(0, 1).isEmpty()) return unrecorded(capability, request, scope, usable, "no journal");
            var state = project.view().state();
            var descriptor = capability.descriptor();
            var registered = state.capabilities().get(descriptor.reference());
            if (registered == null || !registered.descriptorDigest().equals(CapabilityDescriptorDigest.of(descriptor))) {
                return unrecorded(capability, request, scope, usable, "not installed in the journal");
            }
            var withheld = withheld(registered);
            if (withheld.isPresent()) return new CapabilityResult.Failure<>("NOT_SELECTABLE", withheld.get(), false);
            var goal = activeGoal(state, scope);
            if (goal.isEmpty()) return unrecorded(capability, request, scope, usable, "no active goal");
            Optional<CapabilityResult<O>> answered = attempt(goal.get(), registered, new WriteScope.Nothing(),
                    capability.longestInvocation(), context -> ended(capability.execute(request, context), usable));
            return answered.isPresent() ? answered.get()
                    : unrecorded(capability, request, scope, usable, "the journal did not start the attempt");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot record the capability call", e);
        }
    }

    @Override
    public Optional<String> withheld(Capability<?, ?> capability) {
        try {
            if (project.journal().readAfter(0, 1).isEmpty()) return Optional.empty();
            return Optional.ofNullable(project.view().state().capabilities().get(capability.descriptor().reference()))
                    .flatMap(AttemptRunner::withheld);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read whether the capability may be asked", e);
        }
    }

    private static Optional<String> withheld(RegisteredCapability registered) {
        return registered.eligibleAt(Instant.now()) ? Optional.empty()
                : Optional.of(JournalCandidateCapabilities.key(registered.descriptor().reference())
                        + " is " + registered.status() + " in the project journal");
    }

    private static <O> Ended<CapabilityResult<O>> ended(CapabilityResult<O> result, Predicate<O> usable) {
        return switch (result) {
            case CapabilityResult.Failure<O> failure -> new Ended<>(result, ExecutionStatus.FAILED, failure.errorCode());
            case CapabilityResult.Success<O> success -> new Ended<>(result,
                    usable.test(success.output()) ? ExecutionStatus.SUCCEEDED : ExecutionStatus.FAILED,
                    success.output().getClass().getSimpleName());
        };
    }

    private static <I, O> CapabilityResult<O> unrecorded(Capability<I, O> capability, I request, Scope scope,
                                                         Predicate<O> usable, String why) {
        log.info("Capability call without a journaled attempt: {} ({})", capability.descriptor().reference().id().value(), why);
        return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
    }

    /** The goal the call serves, or the nearest one above it that is still active. */
    private Optional<GoalId> activeGoal(KernelSnapshot state, Scope scope) {
        return scope.goals().stream().map(goal -> new GoalId(scopedId(project.projectId(), "goal", goal)))
                .filter(state::isGoalActive).findFirst();
    }

    /** Runs {@code work} as an attempt of {@code registered}; empty when the journal does not start one. */
    <T> Optional<T> attempt(GoalId goal, RegisteredCapability registered, WriteScope writable, Duration longest,
                            Work<T> work) throws IOException {
        var journal = project.journal();
        var projectId = project.projectId();
        var begun = journal.withWriteLock(() -> start(journal, projectId, goal, registered, writable, longest));
        if (begun.isEmpty()) return Optional.empty();
        var started = begun.get();
        var time = Duration.between(Instant.now(), started.deadline());
        var context = new ExecutionContext(InvocationId.random(), started.id(), goal, registered.executor(), started.deadline(),
                new ResourceBudget(time.isNegative() ? Duration.ZERO : time, Long.MAX_VALUE, Long.MAX_VALUE));
        var status = ExecutionStatus.FAILED;
        var result = "no answer";
        try {
            var ended = work.run(context);
            status = ended.status();
            result = ended.result();
            return Optional.ofNullable(ended.value());
        } finally {
            // T4-MM: a call that ended because its thread was interrupted was cancelled, not failed. The flag is cleared
            // while the attempt is recorded (an interrupted thread cannot be trusted with file I/O) and set again after.
            boolean interrupted = Thread.interrupted();
            var finished = interrupted && status == ExecutionStatus.FAILED ? ExecutionStatus.CANCELLED : status;
            var said = result;
            try {
                journal.withWriteLock(() -> {
                    var kernel = kernel(journal);
                    var at = Instant.now();
                    var recorded = kernel.submit(new Finish(metadata(kernel, projectId, at), started.id(), finished, said),
                            new AuthorityContext(started.orchestrator(), at, REASON));
                    if (recorded instanceof SubmissionResult.Denied denied) {
                        throw new IOException("Capability command refused: " + denied.rejection());
                    }
                    return null;
                });
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    private Optional<Started> start(FileEventJournal journal, UUID projectId, GoalId goal, RegisteredCapability registered,
                                    WriteScope writable, Duration longest) {
        var kernel = kernel(journal);
        var snapshot = kernel.snapshot();
        var reference = registered.descriptor().reference();
        var current = snapshot.capabilities().get(reference);
        if (!Objects.equals(registered, current) || !snapshot.isGoalActive(goal)) return Optional.empty();
        var orchestrator = new ActorId(scopedId(projectId, "actor", "adaptive-capability-strategy"));
        ensureOrchestratorGrant(journal, snapshot, orchestrator, goal);
        var now = Instant.now();
        closeAbandonedAttempts(kernel, projectId, orchestrator, now);
        var id = ExecutionAttemptId.random();
        var expires = current.certification().orElseThrow().validUntil();
        var latest = now.plus(longest);
        var deadline = latest.isBefore(expires) ? latest : expires;
        var started = kernel.submit(new Start(metadata(kernel, projectId, now), id, goal, reference, writable, deadline),
                new AuthorityContext(orchestrator, now, REASON));
        return started instanceof SubmissionResult.Committed ? Optional.of(new Started(id, orchestrator, deadline)) : Optional.empty();
    }

    /**
     * T4-MM: the attempts this orchestrator started that never reported back -- the JVM ended during the call, so the
     * {@code finally} that records the outcome never ran -- are closed once their deadline has passed; the kernel
     * records them {@code TIMED_OUT}. An attempt still {@code RUNNING} here and past its deadline is one nobody will
     * finish.
     */
    private void closeAbandonedAttempts(KernelSubmissionService kernel, UUID projectId, ActorId orchestrator, Instant now) {
        for (var attempt : List.copyOf(kernel.snapshot().attempts().values())) {
            if (attempt.status() != ExecutionStatus.RUNNING) continue;
            var grant = kernel.snapshot().authorityGrants().get(new GrantId(attempt.id().value()));
            if (grant == null || !grant.grantedBy().equals(orchestrator) || now.isBefore(grant.expiresAt())) continue;
            var closed = kernel.submit(new Finish(metadata(kernel, projectId, now), attempt.id(), ExecutionStatus.FAILED,
                    "never reported back before its deadline"), new AuthorityContext(orchestrator, now, REASON));
            if (closed instanceof SubmissionResult.Denied denied) {
                log.warn("An abandoned capability attempt {} could not be closed: {}", attempt.id().value(), denied.rejection());
            } else {
                log.info("Closed capability attempt {}: it never reported back before its deadline", attempt.id().value());
            }
        }
    }

    private static void ensureOrchestratorGrant(FileEventJournal journal, KernelSnapshot snapshot, ActorId orchestrator,
                                                GoalId goal) {
        var grantId = new GrantId(scopedId(goal.value(), "grant", "adaptive-capability-strategy"));
        if (snapshot.authorityGrants().containsKey(grantId)) return;
        var actor = journal.readAfter(0, 1).getFirst().actor();
        var resource = CapabilityExecutionHandlers.goalResource(goal);
        var effects = new ArrayList<DomainEvent>();
        if (!snapshot.actors().containsKey(orchestrator)) {
            effects.add(new ActorRegistered(new Actor(orchestrator, "Adaptive capability execution", ActorType.ORCHESTRATOR, Set.of(), true)));
        }
        effects.add(new AuthorityGranted(new AuthorityGrant(grantId, orchestrator, actor, CapabilityExecutionHandlers.MANAGE_EXECUTION,
                new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX)));
        var command = scopedId(goal.value(), "command", "enable-adaptive-capability-execution");
        JournalCandidateCapabilities.appendBootstrapEvents(journal, snapshot.revision(), command, effects);
    }

    private static KernelSubmissionService kernel(FileEventJournal journal) {
        return new KernelSubmissionService(KernelSnapshot.empty(), journal,
                new AuthorityVerifier(CapabilityExecutionHandlers::access),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), CapabilityExecutionHandlers.all());
    }

    private static CommandMetadata metadata(KernelSubmissionService kernel, UUID project, Instant now) {
        return new CommandMetadata(UUID.randomUUID(), project, null, kernel.snapshot().revision(), now);
    }
}
