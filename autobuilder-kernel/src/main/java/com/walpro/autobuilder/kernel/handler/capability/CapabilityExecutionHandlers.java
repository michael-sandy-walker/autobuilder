package com.walpro.autobuilder.kernel.handler.capability;

import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Start;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Finish;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.CandidateWrite;
import com.walpro.autobuilder.kernel.domain.capability.WriteScope;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.execution.ExecutionCompleted;
import com.walpro.autobuilder.kernel.event.execution.ExecutionRequested;
import com.walpro.autobuilder.kernel.event.execution.ExecutionStarted;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Grants a promoted implementation one time-limited, goal-bound attempt. The attempt may propose changes only when the
 * capability asks for that permission and the scope names what it may write; one that writes nothing may only run.
 */
public final class CapabilityExecutionHandlers {
    /** All an attempt without a write scope is granted, on nothing but itself. */
    public static final Permission ANSWER = new Permission("kernel", "answer-capability-attempt");
    public static final Permission MANAGE_EXECUTION = new Permission("kernel", "manage-capability-execution");

    private CapabilityExecutionHandlers() {}

    public static List<CommandHandler<?>> all() {
        return List.of(new StartHandler(), new FinishHandler());
    }

    public static ResourceReference goalResource(GoalId goalId) {
        return new ResourceReference("goal", goalId.value().toString());
    }


    private static ResourceReference attemptResource(ExecutionAttemptId id) {
        return new ResourceReference("execution-attempt", id.value().toString());
    }

    public static Optional<List<AccessRequirement>> access(KernelCommand command, KernelSnapshot snapshot) {
        return switch (command) {
            case Start start -> Optional.of(List.of(new AccessRequirement(MANAGE_EXECUTION, goalResource(start.goalId()))));
            case Finish finish -> Optional.ofNullable(snapshot.attempts().get(finish.attemptId()))
                    .map(attempt -> List.of(new AccessRequirement(MANAGE_EXECUTION, goalResource(attempt.goalId()))));
            case ProposeMutationCommand proposal -> Optional.of(List.of(
                    new AccessRequirement(CandidateWrite.PROPOSE, attemptResource(proposal.attemptId()))));
            default -> Optional.empty();
        };
    }

    private static final class StartHandler implements CommandHandler<Start> {
        @Override
        public Class<Start> commandType() { return Start.class; }

        @Override
        public KernelDecision handle(Start command, KernelSnapshot snapshot, DecisionContext context) {
            if (snapshot.actors().get(context.actor()).type() != ActorType.ORCHESTRATOR) {
                return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY);
            }
            if (!snapshot.isGoalActive(command.goalId())) return Rejected.of(RejectionCode.GOAL_NOT_ACTIVE);
            var registered = snapshot.capabilities().get(command.capability());
            if (registered == null) return Rejected.of(RejectionCode.CAPABILITY_NOT_FOUND);
            var now = context.decisionTime();
            if (!registered.eligibleAt(now)) return Rejected.of(RejectionCode.CAPABILITY_NOT_CERTIFIED);
            var grantId = new GrantId(command.attemptId().value());
            if (snapshot.attempts().containsKey(command.attemptId()) || snapshot.authorityGrants().containsKey(grantId)
                    || command.deadline() == null || !now.isBefore(command.deadline())
                    || command.deadline().isAfter(registered.certification().orElseThrow().validUntil())) {
                return Rejected.of(RejectionCode.INVALID_COMMAND, "Invalid capability attempt or deadline");
            }
            var executor = snapshot.actors().get(registered.executor());
            if (executor == null || !executor.active() || command.writable() == null
                    || command.writable() instanceof WriteScope.Artifacts listed && listed.ids().isEmpty()
                    || !registered.descriptor().permissions().equals(asked(command.writable()))) {
                return Rejected.of(RejectionCode.INSUFFICIENT_AUTHORITY, "Cannot grant the capability's requested scope");
            }
            var attempt = new ExecutionAttempt(command.attemptId(), Optional.empty(), command.goalId(), command.capability(),
                    executor.id(), ExecutionStatus.REQUESTED, now, Optional.empty(), Optional.empty());
            var resources = switch (command.writable()) {
                case WriteScope.Artifacts listed -> listed.ids().stream().map(CandidateWrite::artifact)
                        .collect(Collectors.toSet());
                case WriteScope.WholeProject whole -> new java.util.HashSet<>(java.util.Set.of(CandidateWrite.WHOLE_PROJECT));
                case WriteScope.Nothing nothing -> new java.util.HashSet<ResourceReference>();
            };
            resources.add(attemptResource(attempt.id()));
            var grant = new AuthorityGrant(grantId, executor.id(), context.actor(),
                    command.writable() instanceof WriteScope.Nothing ? ANSWER : CandidateWrite.PROPOSE,
                    new ResourceScope(resources), now, command.deadline());
            return Accepted.of(new ExecutionRequested(attempt), new AuthorityGranted(grant), new ExecutionStarted(attempt.id()));
        }
    }

    /** The permissions a capability must have asked for to be given {@code scope}: exactly these. */
    private static java.util.Set<PermissionRequirement> asked(WriteScope scope) {
        return scope instanceof WriteScope.Nothing ? java.util.Set.of() : java.util.Set.of(CandidateWrite.ARTIFACT_WRITE);
    }

    private static final class FinishHandler implements CommandHandler<Finish> {
        @Override
        public Class<Finish> commandType() { return Finish.class; }

        @Override
        public KernelDecision handle(Finish command, KernelSnapshot snapshot, DecisionContext context) {
            var attempt = snapshot.attempts().get(command.attemptId());
            var grant = snapshot.authorityGrants().get(new GrantId(command.attemptId().value()));
            if (attempt == null || grant == null || !grant.grantedBy().equals(context.actor())
                    || attempt.status() != ExecutionStatus.RUNNING) {
                return Rejected.of(RejectionCode.ATTEMPT_SCOPE_MISMATCH);
            }
            var status = command.status();
            if (!context.decisionTime().isBefore(grant.expiresAt())) status = ExecutionStatus.TIMED_OUT;
            if (status == null || status == ExecutionStatus.REQUESTED || status == ExecutionStatus.RUNNING) {
                return Rejected.of(RejectionCode.INVALID_COMMAND);
            }
            return Accepted.of(new ExecutionCompleted(attempt.id(), status, Optional.empty(), command.rationale()));
        }
    }
}
