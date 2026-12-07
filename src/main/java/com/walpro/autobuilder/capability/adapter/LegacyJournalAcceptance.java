package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.kernel.handler.mutation.AcceptMutationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.invariant.mutation.AcceptMutationVersionInvariant;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Records a synchronous decision in the project journal during the acceptance migration. */
@Component
@ConditionalOnExpression("(${autobuilder.kernel.project-journal-enabled:false} and ${autobuilder.kernel.shadow-enabled:false}) or ${autobuilder.kernel.fenced-publication-enabled:false}")
final class LegacyJournalAcceptance {
    private static final Permission ACCEPT = new Permission("autobuilder", "accept-observed-mutation");
    private static final CapabilityReference EVOLUTION = new CapabilityReference(
            new CapabilityId("autobuilder", "legacy-evolution"), new CapabilityVersion("1"));

    private final LegacyProjectKernel project;
    private final Function<String, GoalEntity> liveGoals;

    @Autowired
    LegacyJournalAcceptance(LegacyProjectKernel project, ObjectProvider<GoalPlannerService> goals) {
        this(project, id -> goals.getObject().getGoalById(id));
    }

    LegacyJournalAcceptance(LegacyProjectKernel project, Function<String, GoalEntity> liveGoals) {
        this.project = project;
        this.liveGoals = liveGoals;
    }

    SubmissionResult record(LegacyCandidateObserver.Observation candidate, Path report) throws IOException {
        var journal = project.journal();
        var first = journal.readAfter(0, 1).stream().findFirst();
        if (first.isEmpty() || !(first.get().payload() instanceof ProjectBootstrapped bootstrap)
                || !bootstrap.projectId().equals(candidate.project())) {
            throw new IOException("Evaluation has no initialized project journal");
        }
        var record = Files.readAllBytes(report);
        var evaluation = KernelPersistenceJson.createMapper().readValue(record, LegacyEvaluationObserver.Observation.class);
        if (!candidate.id().equals(evaluation.candidateId())) {
            throw new IOException("Evaluation refers to a different candidate");
        }
        var store = project.contentStore();
        var source = new FileContentStore(report.getParent().resolve("content"));
        for (var base : candidate.baseRevisions().values()) LegacyProjectImport.copy(base.content(), source, store);
        for (var change : candidate.changes().changes()) {
            switch (change) {
                case ArtifactCreation creation -> LegacyProjectImport.copy(creation.candidate().content(), source, store);
                case ArtifactModification modification -> LegacyProjectImport.copy(modification.candidate().content(), source, store);
                default -> {}
            }
        }
        var evidence = LegacyMutationEvidence.capture(candidate, evaluation,
                store.store(new ByteArrayInputStream(record), "application/json"));
        var mutation = new MutationId(candidate.id());
        var goal = new GoalId(scopedId(candidate.project(), "goal", candidate.legacyGoal()));
        var state = new ReplayingStateRepository(KernelSnapshot.empty(), journal, new KernelEventReducer());
        var snapshot = state.load();
        var known = snapshot.findMutation(mutation).map(value -> value.proposal()).orElse(null);
        var knownAttempt = known == null ? null : snapshot.attempts().get(known.attemptId());
        boolean scoped = knownAttempt != null && snapshot.capabilities().containsKey(knownAttempt.capability());
        if (scoped && (knownAttempt.status() != ExecutionStatus.SUCCEEDED || !known.goalId().equals(goal)
                || !known.changeSet().equals(candidate.changes()))) {
            return new SubmissionResult.Denied(Rejected.of(RejectionCode.ATTEMPT_SCOPE_MISMATCH));
        }
        // A candidate the journal already holds keeps the attempt and author it was recorded with.
        var attempt = knownAttempt != null ? knownAttempt : observedAttempt(candidate, goal, snapshot);
        var proposal = knownAttempt != null ? known : new MutationProposal(mutation, goal, attempt.id(), attempt.executor(),
                candidate.changes(), candidate.priorCandidateId() == null ? "Observed legacy proposal"
                        : "Compile repair of candidate " + candidate.priorCandidateId(), candidate.capturedAt());
        var attemptId = attempt.id();
        var evaluator = new ActorId(scopedId(candidate.project(), "actor", "journal-evaluator"));
        var resource = new ResourceReference("project-mutation", candidate.project().toString());
        var grantId = new GrantId(scopedId(candidate.project(), "grant", "accept-observed-mutation"));
        var observeCommand = scopedId(evaluation.id(), "command", "observe-evaluation");
        var reducer = new KernelEventReducer();
        if (!legacyGoalActive(candidate.legacyGoal())) {
            return new SubmissionResult.Denied(Rejected.of(RejectionCode.GOAL_NOT_ACTIVE));
        }
        if (journal.findCommand(observeCommand).isEmpty()) {
            List<DomainEvent> payloads = new ArrayList<>(newGoalScope(candidate, snapshot));
            if (!snapshot.actors().containsKey(evaluator)) {
                payloads.add(new ActorRegistered(new Actor(evaluator, "Project mutation evaluator", ActorType.SERVICE,
                        Set.of(), true)));
                payloads.add(new AuthorityGranted(new AuthorityGrant(grantId, evaluator, first.get().actor(), ACCEPT,
                        new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX)));
            }
            payloads.add(new MutationEvaluationObserved(proposal, attempt, evidence, evaluation.cycle(), candidate.baseRevisions()));
            List<EventEnvelope> events = new ArrayList<>();
            var current = snapshot;
            for (var payload : payloads) {
                var event = EventEnvelope.current(EventId.random(), observeCommand, candidate.project(), Optional.empty(),
                        current.revision() + 1, first.get().actor(),
                        evaluation.observedAt(), payload);
                current = reducer.apply(current, event);
                events.add(event);
            }
            if (journal.appendAtomically(observeCommand, snapshot.revision(), events) instanceof CommitResult.Conflict) {
                return new SubmissionResult.Denied(Rejected.of(RejectionCode.CONCURRENT_MODIFICATION));
            }
        }

        var observed = state.load();
        if (observed.findEvidence(evidence.id()).filter(evidence::equals).isEmpty()
                || observed.findMutation(mutation).filter(previous ->
                        previous.proposal().changeSet().equals(proposal.changeSet())
                                && previous.proposal().attemptId().equals(attemptId)
                                && previous.goalId().equals(goal)).isEmpty()) {
            return new SubmissionResult.Denied(Rejected.of(RejectionCode.EVIDENCE_VERSION_MISMATCH));
        }

        var kernel = new KernelSubmissionService(KernelSnapshot.empty(), journal,
                new AuthorityVerifier((command, revision) -> command instanceof AcceptMutationCommand accept
                        && accept.mutationId().equals(mutation)
                        ? Optional.of(List.of(new AccessRequirement(ACCEPT, resource))) : Optional.empty()),
                new InvariantEngine(List.of(new AcceptMutationVersionInvariant())),
                new RegisteredPolicyEngine(List.of()), List.of(new AcceptMutationHandler(
                        (pending, supporting, current, authority) -> {
                            if (!legacyGoalActive(candidate.legacyGoal())) {
                                return List.of(new Violation(RejectionCode.GOAL_NOT_ACTIVE,
                                        "Legacy goal is no longer active", Map.of()));
                            }
                            if (current.findEvidence(evidence.id()).filter(evidence::equals).isEmpty()
                                    || !evidence.subject().equals(new EvidenceSubject.MutationSubject(pending.id()))
                                    || !evidence.evaluatedVersions().equals(
                                            LegacyMutationEvidence.versions(pending.proposal().changeSet()))) {
                                return List.of(new Violation(RejectionCode.EVIDENCE_VERSION_MISMATCH,
                                        "Evaluation does not match the recorded candidate", Map.of()));
                            }
                            return LegacyMutationEvidence.evaluate(candidate, evaluation, evidence.id(), supporting);
                        })));
        var commandId = scopedId(evaluation.id(), "command", "accept-mutation");
        return kernel.submit(new AcceptMutationCommand(
                new CommandMetadata(commandId, candidate.project(), null, kernel.snapshot().revision(),
                        evaluation.observedAt()), mutation, Set.of(evidence.id()), "Replayed observed evaluation"),
                new AuthorityContext(evaluator, evaluation.observedAt(), "project-journal-evaluation"));
    }

    /**
     * The attempt an observed candidate is recorded under. A repaired candidate is the repair's own attempt, a child of
     * the attempt that proposed the candidate it repaired: that one's journal attempt when the journal holds it, otherwise
     * the identity an observed original gets.
     */
    private static ExecutionAttempt observedAttempt(LegacyCandidateObserver.Observation candidate, GoalId goal,
                                                    KernelSnapshot snapshot) {
        var project = candidate.project();
        var observed = new ExecutionAttemptId(scopedId(project, "attempt", candidate.legacyAttempt()));
        var at = candidate.capturedAt();
        if (candidate.priorCandidateId() == null) {
            var author = new ActorId(UUID.nameUUIDFromBytes((project + ":legacy-evolution").getBytes(UTF_8)));
            return new ExecutionAttempt(observed, Optional.empty(), goal, EVOLUTION, author, ExecutionStatus.SUCCEEDED,
                    at, Optional.empty(), Optional.of(at));
        }
        var parent = snapshot.findMutation(new MutationId(candidate.priorCandidateId()))
                .map(original -> original.proposal().attemptId()).orElse(observed);
        var repair = new ExecutionAttemptId(scopedId(project, "repair-attempt", candidate.id().toString()));
        return new ExecutionAttempt(repair, Optional.of(parent), goal, LegacyKernelIdentity.COMPILE_REPAIR,
                LegacyKernelIdentity.repairAuthor(project), ExecutionStatus.SUCCEEDED, at, Optional.empty(), Optional.of(at));
    }

    private boolean legacyGoalActive(String id) {
        var current = liveGoals.apply(id);
        return current != null && current.getStatus() == GoalStatus.ACTIVE;
    }

    /** Records parent descriptions first when planning created a goal after project bootstrap. */
    private List<GoalCreated> newGoalScope(LegacyCandidateObserver.Observation candidate, KernelSnapshot snapshot)
            throws IOException {
        var ancestry = new ArrayList<GoalCreated>();
        var visited = new HashSet<String>();
        String id = candidate.legacyGoal();
        while (id != null && !snapshot.containsGoal(new GoalId(scopedId(candidate.project(), "goal", id)))) {
            var legacy = liveGoals.apply(id);
            if (!visited.add(id) || legacy == null || !id.equals(legacy.getId())) {
                throw new IOException("Cannot resolve legacy goal scope for " + candidate.legacyGoal());
            }
            ancestry.add(new GoalCreated(com.walpro.autobuilder.goal.GoalEntityMapping.goal(candidate.project(), legacy)));
            id = legacy.getParentId();
        }
        return ancestry.reversed();
    }

}
