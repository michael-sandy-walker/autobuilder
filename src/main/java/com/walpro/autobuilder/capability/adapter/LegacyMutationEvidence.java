package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.analysis.heuristic.HeuristicNegotiator;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.model.MutationAcceptanceState;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;

final class LegacyMutationEvidence {
    private LegacyMutationEvidence() {}

    static Evidence capture(LegacyCandidateObserver.Observation candidate,
                            LegacyEvaluationObserver.Observation evaluation, ContentReference payload) {
        if (!candidate.id().equals(evaluation.candidateId())) {
            throw new IllegalArgumentException("Evaluation refers to a different candidate");
        }
        return new Evidence(new EvidenceId(evaluation.id()), new EvidenceType("autobuilder", "legacy-evaluation", 1),
                new EvidenceSubject.MutationSubject(new MutationId(candidate.id())), versions(candidate.changes()),
                new ActorId(scopedId(candidate.project(), "actor", "legacy-evaluation")), Optional.empty(),
                payload, evaluation.observedAt());
    }

    /** Deletions are bound by the mutation subject with its exact change set. */
    static Map<ArtifactId, ArtifactVersion> versions(ArtifactChangeSet changes) {
        Map<ArtifactId, ArtifactVersion> versions = new HashMap<>();
        for (var change : changes.changes()) {
            switch (change) {
                case ArtifactCreation creation ->
                        versions.put(change.artifactId(), creation.candidate().reference().version());
                case ArtifactModification modification ->
                        versions.put(change.artifactId(), modification.candidate().reference().version());
                default -> {}
            }
        }
        return versions;
    }

    static List<Violation> evaluate(
            LegacyCandidateObserver.Observation candidate, LegacyEvaluationObserver.Observation evaluation,
            EvidenceId evidence, Set<EvidenceId> supporting
    ) {
        if (!supporting.contains(evidence) || evaluation.build().result() != BuildResult.COMPILE_OK) {
            return List.of(new Violation(RejectionCode.INSUFFICIENT_EVIDENCE,
                    "Acceptance requires a successful probe", Map.of()));
        }
        var defects = evaluation.heuristicOpinions().stream()
                .filter(opinion -> opinion.defectFinding() && opinion.mutationState() == MutationAcceptanceState.REJECTED)
                .map(opinion -> new Violation(RejectionCode.POLICY_VIOLATION, opinion.rationale(),
                        Map.of("heuristic", opinion.name())))
                .toList();
        if (!defects.isEmpty()) return defects;

        var modelState = evaluation.modelOutcome() == null
                ? MutationAcceptanceState.NOT_EVALUATED : evaluation.modelOutcome().mutationState();
        var replay = HeuristicNegotiator.mutationStateFromOpinions(modelState, evaluation.heuristicOpinions());
        var gate = evaluation.originatingGate();
        if (evaluation.testDelta() != null && evaluation.testDelta().better()
                || gate != null && gate.witnessedPass() && measurementMatchesCandidate(gate, candidate)
                || replay == MutationAcceptanceState.ACCEPTED) {
            return List.of();
        }
        return List.of(new Violation(RejectionCode.INSUFFICIENT_EVIDENCE,
                "Recorded votes and gate evidence do not support acceptance", Map.of()));
    }

    private static boolean measurementMatchesCandidate(LegacyEvaluationObserver.OriginatingGateObservation gate,
                                                       LegacyCandidateObserver.Observation candidate) {
        if (gate.inputs().isEmpty()) return true; // Older package-gate observations bind the exact changed files.
        var paths = new HashMap<ArtifactReference, String>();
        candidate.baseRevisions().forEach((path, revision) -> paths.put(revision.reference(), path));
        return candidate.changes().changes().stream().allMatch(change -> switch (change) {
            case ArtifactCreation creation -> creation.candidate().content().digest().value()
                    .equals(gate.inputs().get(creation.artifact().name()));
            case ArtifactModification modification -> paths.containsKey(modification.base())
                    && modification.candidate().content().digest().value().equals(gate.inputs().get(paths.get(modification.base())));
            case ArtifactDeletion deletion -> paths.containsKey(deletion.base())
                    && !gate.inputs().containsKey(paths.get(deletion.base()));
        });
    }

}
