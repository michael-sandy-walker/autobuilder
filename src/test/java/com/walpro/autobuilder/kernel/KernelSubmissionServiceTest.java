package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.capability.adapter.CandidateManifestCapture;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.goal.CreateGoalCommand;
import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.domain.policy.PolicyDecision;
import com.walpro.autobuilder.kernel.domain.policy.KernelPolicy;
import com.walpro.autobuilder.kernel.domain.policy.PolicyId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;
import com.walpro.autobuilder.kernel.domain.policy.PolicyVersion;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.handler.goal.CreateGoalHandler;
import com.walpro.autobuilder.kernel.handler.mutation.AcceptMutationHandler;
import com.walpro.autobuilder.kernel.handler.mutation.ProposeMutationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.invariant.mutation.AcceptMutationVersionInvariant;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class KernelSubmissionServiceTest {
    @TempDir
    Path directory;

    private final ActorId actor = ActorId.random();
    private final AuthorityContext authority = new AuthorityContext(actor, Instant.EPOCH, "test session");
    private final ResourceReference resource = new ResourceReference("project", "test");
    private final Permission permission = new Permission("kernel", "create-goal");

    @Test
    void committedGoalIsImmediatelyVisibleAndSurvivesReopening() {
        var command = createGoal(0);
        var kernel = kernel(true);
        var committed = (SubmissionResult.Committed) kernel.submit(command, authority);

        assertThat(committed.revision()).isEqualTo(1);
        assertThat(committed.duplicate()).isFalse();
        assertThat(kernel.snapshot().goals().get(command.goalId()).status()).isEqualTo(GoalStatus.CREATED);

        var reopened = kernel(true);
        assertThat(reopened.snapshot()).isEqualTo(kernel.snapshot());
        var duplicate = (SubmissionResult.Committed) reopened.submit(command, authority);

        assertThat(duplicate.duplicate()).isTrue();
        assertThat(duplicate.events()).isEqualTo(committed.events());
        assertThat(reopened.snapshot().revision()).isEqualTo(1);
        assertThat(rejection(reopened.submit(createGoal(0), authority)))
                .isEqualTo(RejectionCode.CONCURRENT_MODIFICATION);
        assertThat(rejection(reopened.submit(command, unknownActor())))
                .isEqualTo(RejectionCode.INSUFFICIENT_AUTHORITY);
    }

    @Test
    void authorityAndPolicyRejectionsLeaveTheJournalEmpty() {
        var kernel = kernel(false);

        assertThat(rejection(kernel.submit(createGoal(0), unknownActor())))
                .isEqualTo(RejectionCode.INSUFFICIENT_AUTHORITY);
        assertThat(rejection(kernel.submit(createGoal(0), authority)))
                .isEqualTo(RejectionCode.POLICY_VIOLATION);
        assertThat(kernel.snapshot().revision()).isZero();
        assertThat(kernel.snapshot().goals()).isEmpty();
    }

    @Test
    void distinctCommandsCompetingForTheSameRevisionCanOnlyCommitOnce() throws Exception {
        var first = kernel(true);
        var second = kernel(true);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> first.submit(createGoal(0), authority));
            var b = workers.submit(() -> second.submit(createGoal(0), authority));
            assertThat(List.of(a.get(), b.get())).filteredOn(SubmissionResult.Committed.class::isInstance)
                    .hasSize(1);
            assertThat(first.snapshot().goals()).hasSize(1);
            assertThat(second.snapshot().revision()).isEqualTo(1);
        }
    }

    @Test
    void journalsAnExactProposalAndReplaysAcceptanceWithPolicyProvenance() {
        var goal = new Goal(GoalId.random(), Optional.empty(),
                new GoalSpecification("goal", "objective", Set.of(), List.of()),
                List.of(), List.of(), GoalStatus.ACTIVE);
        var attempt = new ExecutionAttempt(
                ExecutionAttemptId.random(), Optional.empty(), goal.id(),
                new CapabilityReference(new CapabilityId("test", "evolution"), new CapabilityVersion("1")),
                actor, ExecutionStatus.SUCCEEDED, Instant.EPOCH, Optional.of(Instant.EPOCH),
                Optional.of(Instant.EPOCH)
        );
        var capture = new CandidateManifestCapture(new FileContentStore(directory.resolve("content")));
        var changes = capture.capture(UUID.randomUUID(), Map.of(), Map.of("file", new byte[]{1, 2}),
                actor, Instant.EPOCH).orElseThrow();
        var id = MutationId.random();
        var kernel = kernel(true, Map.of(goal.id(), goal), Map.of(attempt.id(), attempt));
        var unrelated = new ProposeMutationCommand(metadata(0), id, goal.id(), ExecutionAttemptId.random(),
                changes, "new file");
        assertThat(rejection(kernel.submit(unrelated, authority))).isEqualTo(RejectionCode.ATTEMPT_SCOPE_MISMATCH);
        var proposal = new ProposeMutationCommand(metadata(0), id, goal.id(), attempt.id(), changes, "new file");
        assertThat(kernel.submit(proposal, authority)).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().mutations().get(id).proposal().changeSet()).isEqualTo(changes);

        var acceptance = new AcceptMutationCommand(metadata(1), id, Set.of(), "test decision");
        assertThat(kernel.submit(acceptance, authority)).isInstanceOf(SubmissionResult.Committed.class);
        var reopened = kernel(true, Map.of(goal.id(), goal), Map.of(attempt.id(), attempt));
        var accepted = reopened.snapshot().mutations().get(id);
        assertThat(accepted.status()).isEqualTo(MutationStatus.ACCEPTED);
        assertThat(accepted.acceptance().orElseThrow().evaluatedPolicies()).containsExactly(policy());
        assertThat(reopened.snapshot().revision()).isEqualTo(2);
        assertThat(reopened.snapshot().artifacts()).isEmpty();
    }

    private KernelSubmissionService kernel(boolean allow) {
        return kernel(allow, Map.of(), Map.of());
    }

    private KernelSubmissionService kernel(
            boolean allow, Map<GoalId, Goal> goals, Map<ExecutionAttemptId, ExecutionAttempt> attempts
    ) {
        var grantId = new GrantId(actor.value());
        var grant = new AuthorityGrant(grantId, actor, actor, permission,
                new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX);
        var seed = new KernelSnapshot(
                0, goals, Set.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of(),
                Map.of(), Map.of(), Map.of(), attempts,
                Map.of(actor, new Actor(actor, "test", ActorType.SERVICE, Set.of(), true)),
                Map.of(grantId, grant), Set.of(policy())
        );
        return new KernelSubmissionService(
                seed, new FileEventJournal(directory.resolve("journal.json")),
                new AuthorityVerifier((command, snapshot) ->
                        Optional.of(List.of(new AccessRequirement(permission, resource)))),
                new InvariantEngine(List.of(new AcceptMutationVersionInvariant())),
                new RegisteredPolicyEngine(List.of(new TestPolicy(policy(), allow))),
                List.of(new CreateGoalHandler(), new ProposeMutationHandler(),
                        new AcceptMutationHandler((mutation, evidence, snapshot, context) -> List.of()))
        );
    }

    private CreateGoalCommand createGoal(long expectedRevision) {
        return new CreateGoalCommand(
                metadata(expectedRevision),
                GoalId.random(), Optional.empty(),
                new GoalSpecification("goal", "objective", Set.of(), List.of()), List.of(), List.of()
        );
    }

    private CommandMetadata metadata(long revision) {
        return new CommandMetadata(UUID.randomUUID(), UUID.randomUUID(), null, revision, Instant.EPOCH);
    }

    private PolicyReference policy() {
        return new PolicyReference(new PolicyId("test", "decision"), new PolicyVersion("1"));
    }

    private AuthorityContext unknownActor() {
        return new AuthorityContext(ActorId.random(), Instant.EPOCH, "different session");
    }

    private record TestPolicy(PolicyReference reference, boolean allow) implements KernelPolicy<KernelCommand> {
        @Override
        public Class<KernelCommand> commandType() {
            return KernelCommand.class;
        }

        @Override
        public PolicyDecision evaluate(KernelCommand command, KernelSnapshot snapshot, AuthorityContext context) {
            return allow ? PolicyDecision.allow() : PolicyDecision.deny("blocked");
        }
    }

    private RejectionCode rejection(SubmissionResult result) {
        return ((SubmissionResult.Denied) result).rejection().code();
    }
}
