package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.ResourceReference;
import com.walpro.autobuilder.kernel.domain.authority.ResourceScope;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.handler.mutation.AcceptMutationHandler;
import com.walpro.autobuilder.kernel.handler.mutation.ProposeMutationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.invariant.mutation.AcceptMutationVersionInvariant;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Compares a conservative kernel decision against the legacy verdict in an isolated journal. */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.shadow-enabled", havingValue = "true")
public class LegacyShadowAcceptance {
    private static final Permission COMPARE = new Permission("kernel-shadow", "compare-mutation");
    private static final CapabilityReference LEGACY_EVOLUTION = new CapabilityReference(
            new CapabilityId("autobuilder", "legacy-evolution"), new CapabilityVersion("1")
    );

    private final LegacyCandidateObserver observations;

    public LegacyShadowAcceptance(LegacyCandidateObserver observations) {
        this.observations = observations;
    }

    void compare(
            LegacyCandidateObserver.Observation candidate, LegacyEvaluationObserver.Observation evaluation,
            Path report
    ) {
        try {
            var directory = observations.storageDirectory();
            var journal = new FileEventJournal(directory.resolve("decision-events-" + evaluation.id() + ".json"));
            var evidence = evidence(candidate, evaluation, report, directory);
            var proposed = new MutationId(candidate.id());
            var goal = new GoalId(scopedId(candidate.project(), "goal", candidate.legacyGoal()));
            var attempt = new ExecutionAttemptId(scopedId(candidate.project(), "attempt", candidate.legacyAttempt()));
            var actor = new ActorId(scopedId(candidate.project(), "actor", "shadow-evaluator"));
            var resource = new ResourceReference("shadow-candidate", candidate.id().toString());
            var seed = seed(candidate, evidence, goal, attempt, actor, resource);
            var kernel = new KernelSubmissionService(
                    seed, journal,
                    new AuthorityVerifier((command, snapshot) ->
                            command instanceof ProposeMutationCommand p && p.mutationId().equals(proposed)
                            || command instanceof AcceptMutationCommand a && a.mutationId().equals(proposed)
                            ? Optional.of(List.of(new AccessRequirement(COMPARE, resource))) : Optional.empty()),
                    new InvariantEngine(List.of(new AcceptMutationVersionInvariant())),
                    new RegisteredPolicyEngine(List.of()),
                    List.of(new ProposeMutationHandler(), new AcceptMutationHandler(
                            (mutation, supporting, snapshot, context) ->
                                    evaluate(evaluation, evidence.id(), supporting)))
            );
            var authority = new AuthorityContext(actor, evaluation.observedAt(), "local-shadow-comparison");
            var result = kernel.submit(new ProposeMutationCommand(
                    metadata(evaluation, "propose", 0), proposed, goal, attempt, candidate.changes(),
                    "Observed legacy proposal"
            ), authority);
            if (result instanceof SubmissionResult.Committed committed) {
                result = kernel.submit(new AcceptMutationCommand(
                        metadata(evaluation, "accept", committed.revision()), proposed,
                        Set.of(evidence.id()), "Initial conservative shadow comparison"
                ), authority);
            }
            var accepted = result instanceof SubmissionResult.Committed;
            var violations = result instanceof SubmissionResult.Denied denied
                    ? denied.rejection().violations() : List.<Violation>of();
            var comparison = new Comparison(candidate.id(), evaluation.id(), evaluation.verdict(),
                    accepted, violations);
            observations.writeObservation(directory.resolve("comparison-" + evaluation.id() + ".json"), comparison);
            if (comparison.disagrees()) {
                log.info("Kernel shadow comparison disagreed with the legacy verdict for candidate {}", candidate.id());
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to compare kernel acceptance for candidate {}: {}", candidate.id(), e.toString());
        }
    }

    private KernelSnapshot seed(
            LegacyCandidateObserver.Observation candidate, Evidence evidence, GoalId goalId,
            ExecutionAttemptId attemptId, ActorId actor, ResourceReference resource
    ) {
        Map<ArtifactId, Artifact> artifacts = new HashMap<>();
        candidate.baseRevisions().forEach((path, revision) -> {
            var ref = revision.reference();
            artifacts.put(ref.id(), new Artifact(ref.id(), CandidateManifestCapture.FILE_TYPE,
                    path, Optional.of(ref.version()), Map.of()));
        });
        var goal = new Goal(goalId, Optional.empty(),
                new GoalSpecification("Legacy goal", candidate.legacyGoal(), Set.of(), List.of()),
                List.of(), List.of(), GoalStatus.ACTIVE);
        var attempt = new ExecutionAttempt(attemptId, Optional.empty(), goalId, LEGACY_EVOLUTION,
                actor, ExecutionStatus.SUCCEEDED, candidate.capturedAt(), Optional.empty(),
                Optional.of(candidate.capturedAt()));
        var grantId = new GrantId(actor.value());
        var grant = new AuthorityGrant(grantId, actor, actor, COMPARE,
                new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX);
        return new KernelSnapshot(0, Map.of(goalId, goal), Set.of(), artifacts, Map.of(),
                Map.of(evidence.id(), evidence), List.of(), List.of(), Map.of(), Map.of(), Map.of(),
                Map.of(attemptId, attempt), Map.of(actor, new Actor(actor, "Shadow evaluator",
                ActorType.SERVICE, Set.of(), true)), Map.of(grantId, grant), Set.of());
    }

    private Evidence evidence(
            LegacyCandidateObserver.Observation candidate, LegacyEvaluationObserver.Observation evaluation,
            Path report, Path directory
    ) throws IOException {
        var artifactVersions = new HashMap<ArtifactId, ArtifactVersion>();
        for (var change : candidate.changes().changes()) {
            switch (change) {
                case ArtifactCreation creation ->
                        artifactVersions.put(creation.artifactId(), creation.candidate().reference().version());
                case ArtifactModification modification ->
                        artifactVersions.put(modification.artifactId(), modification.candidate().reference().version());
                // A deleted artifact has no resulting version. The mutation subject carries the deletion.
                default -> { }
            }
        }
        try (var bytes = Files.newInputStream(report)) {
            var payload = new FileContentStore(directory.resolve("content")).store(bytes, "application/json");
            return new Evidence(new EvidenceId(evaluation.id()), new EvidenceType("autobuilder", "legacy-evaluation", 1),
                    new EvidenceSubject.MutationSubject(new MutationId(candidate.id())), artifactVersions,
                    new ActorId(scopedId(candidate.project(), "actor", "legacy-evaluation")), Optional.empty(),
                    payload, evaluation.observedAt());
        }
    }

    private List<Violation> evaluate(
            LegacyEvaluationObserver.Observation evaluation, EvidenceId evidence, Set<EvidenceId> supporting
    ) {
        if (!supporting.contains(evidence) || evaluation.build().result() != BuildResult.COMPILE_OK) {
            return List.of(new Violation(RejectionCode.INSUFFICIENT_EVIDENCE,
                    "Shadow comparison requires a successful probe", Map.of()));
        }
        var defects = evaluation.heuristicOpinions().stream()
                .filter(opinion -> opinion.defectFinding() && opinion.mutationState() == MutationAcceptanceState.REJECTED)
                .map(opinion -> new Violation(RejectionCode.POLICY_VIOLATION, opinion.rationale(),
                        Map.of("heuristic", opinion.name())))
                .toList();
        if (!defects.isEmpty()) {
            return defects;
        }
        var modelState = evaluation.modelOutcome() == null
                ? MutationAcceptanceState.NOT_EVALUATED : evaluation.modelOutcome().mutationState();
        var replay = HeuristicNegotiator.mutationStateFromOpinions(modelState, evaluation.heuristicOpinions());
        var gate = evaluation.originatingGate();
        if (evaluation.testDelta() != null && evaluation.testDelta().better()
                || gate != null && gate.status() == LegacyEvaluationObserver.GateStatus.PASSED
                || replay == MutationAcceptanceState.ACCEPTED) {
            return List.of();
        }
        return List.of(new Violation(RejectionCode.INSUFFICIENT_EVIDENCE,
                "Recorded votes and gate evidence do not support acceptance", Map.of()));
    }

    private CommandMetadata metadata(LegacyEvaluationObserver.Observation evaluation, String operation, long revision) {
        return new CommandMetadata(scopedId(evaluation.id(), "command", operation), evaluation.id(),
                null, revision, evaluation.observedAt());
    }

    private UUID scopedId(UUID namespace, String kind, String identity) {
        return UUID.nameUUIDFromBytes((namespace + "\n" + kind + "\n" + identity).getBytes(UTF_8));
    }

    record Comparison(
            UUID candidateId, UUID evaluationId, MutationAcceptanceState legacyVerdict,
            boolean kernelAccepted, List<Violation> violations
    ) {
        public boolean disagrees() {
            return kernelAccepted != (legacyVerdict == MutationAcceptanceState.ACCEPTED);
        }
    }
}
