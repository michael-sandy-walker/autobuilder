package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.model.SubgoalMetadata;
import com.walpro.autobuilder.util.HashingUtils;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeRejected;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationEvaluationObserved;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.mutation.LegacyMergeDeferred;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@Component
@ConditionalOnExpression("${autobuilder.kernel.project-journal-enabled:false} and ${autobuilder.kernel.shadow-enabled:false}")
public final class LegacyJournalContributors {
    private final LegacyProjectKernel project;

    LegacyJournalContributors(LegacyProjectKernel project) {
        this.project = project;
    }

    /** Resolves complete contributions at a single journal revision, independent of legacy verdict flags. */
    Witness match(LegacyMergeObserver.Staged staged, LegacyMergeObserver.Manifest manifest) throws IOException {
        var view = read(staged.project());
        var state = view.state();
        var observations = view.observations();
        var decisions = view.decisions();
        var matched = new HashMap<String, AcceptedContribution>();
        var ambiguous = new HashSet<String>();
        for (var mutation : state.mutations().values()) {
            if (mutation.status() != MutationStatus.ACCEPTED || !decisions.containsKey(mutation.id())
                    || !ArtifactBaseVersions.validate(mutation.changes(), state).isEmpty()
                    || mutation.changes().stream().anyMatch(change -> state.isReserved(change.artifactId()))) continue;
            for (var evidenceId : mutation.acceptance().orElseThrow().supportingEvidence()) {
                var observed = observations.get(evidenceId);
                if (observed == null || !mutation.id().equals(observed.proposal().id())) continue;
                var cycle = observed.legacyCycle();
                var contribution = manifest.contributions().get(cycle);
                if (contribution == null || !matches(staged, manifest, observed, contribution)) continue;
                var accepted = new AcceptedContribution(mutation.id(), evidenceId, decisions.get(mutation.id()));
                var prior = matched.putIfAbsent(cycle, accepted);
                if (prior != null && !prior.equals(accepted)) ambiguous.add(cycle);
            }
        }
        ambiguous.forEach(matched::remove);
        var unmatched = new HashSet<>(manifest.contributions().keySet());
        unmatched.removeAll(matched.keySet());
        return new Witness(state.revision(), Map.copyOf(matched), Set.copyOf(unmatched));
    }

    /** Reads the accepted candidate bytes from the journal content store for a single merge selection. */
    public Map<String, Pending> pending(Path output) throws IOException {
        var view = read(project.projectId());
        var state = view.state();
        var store = project.contentStore();
        var pending = new LinkedHashMap<String, Pending>();
        var ambiguous = new HashSet<String>();
        for (var mutation : state.mutations().values()) {
            if (mutation.status() != MutationStatus.ACCEPTED || !view.decisions().containsKey(mutation.id())
                    || !ArtifactBaseVersions.validate(mutation.changes(), state).isEmpty()
                    || mutation.changes().stream().anyMatch(change -> state.isReserved(change.artifactId()))) continue;
            var goal = state.findGoal(mutation.goalId());
            if (goal.isEmpty()) continue;
            for (var evidenceId : mutation.acceptance().orElseThrow().supportingEvidence()) {
                var observed = view.observations().get(evidenceId);
                if (observed == null || !mutation.id().equals(observed.proposal().id())) continue;
                var writes = new LinkedHashMap<String, String>();
                var deletes = new java.util.LinkedHashSet<String>();
                boolean matches = true;
                for (var change : mutation.changes()) {
                    String path = change instanceof ArtifactCreation creation
                            ? creation.artifact().name() : state.artifacts().get(change.artifactId()).name();
                    CompileProbeWorkspace.validatePath(output.toString(), path);
                    var live = output.resolve(path);
                    var base = observed.baseline().get(path);
                    if (base == null ? Files.exists(live)
                            : !Files.isRegularFile(live) || !base.content().digest().value().equals(HashingUtils.hashFileSha256(live))) {
                        matches = false;
                        break;
                    }
                    var revision = switch (change) {
                        case ArtifactCreation creation -> creation.candidate();
                        case ArtifactModification modification -> modification.candidate();
                        case ArtifactDeletion ignored -> null;
                    };
                    if (revision == null) {
                        deletes.add(path);
                    } else {
                        try (var stream = store.retrieve(revision.content().id())) {
                            var bytes = stream.readAllBytes();
                            if (!revision.content().digest().value().equals(HashingUtils.hashBytesSha256(bytes))) {
                                throw new IOException("Journal content digest mismatch at " + path);
                            }
                            var content = new String(bytes, StandardCharsets.UTF_8);
                            if (!java.util.Arrays.equals(bytes, content.getBytes(StandardCharsets.UTF_8))) {
                                throw new IOException("Cannot synthesize a journal candidate with non-UTF-8 content at " + path);
                            }
                            writes.put(path, content);
                        }
                    }
                }
                if (!matches) continue;
                var scope = SubgoalMetadata.of(mutation.goalId().value().toString(), goal.get().specification().objective());
                var entry = new Pending(mutation.id(), scope, Map.copyOf(writes), Set.copyOf(deletes));
                var previous = pending.putIfAbsent(observed.legacyCycle(), entry);
                if (previous != null && !previous.equals(entry)) ambiguous.add(observed.legacyCycle());
            }
        }
        ambiguous.forEach(pending::remove);
        return Map.copyOf(pending);
    }

    /** A journal candidate is retired after this many merge attempts that left it unpublished. */
    static final int MERGE_ATTEMPTS = 3;

    /** Retires candidates whose staged merge failed its build, as the legacy merge rejects its contributors. */
    void reject(String cycle, Set<MutationId> candidates, ActorId actor) throws IOException {
        var view = read(project.projectId());
        var accepted = stillAccepted(view, candidates);
        if (accepted.isEmpty()) return;
        append(view, actor, List.of(new LegacyMergeRejected(mergeId(cycle), accepted)));
    }

    /**
     * Counts one merge attempt that ended with these candidates still accepted and unpublished (a partial match, a
     * skipped or timed-out build, a changed verdict, nothing staged, a failure); the last allowed attempt retires them.
     * Candidates already applied or rejected are left alone, so it can follow every journal-selected merge.
     */
    void defer(String cycle, Set<MutationId> candidates, String reason, ActorId actor) throws IOException {
        var view = read(project.projectId());
        var accepted = stillAccepted(view, candidates);
        if (accepted.isEmpty()) return;
        var retired = accepted.stream().filter(id -> view.deferrals().getOrDefault(id, 0) + 1 >= MERGE_ATTEMPTS)
                .collect(Collectors.toSet());
        var deferred = new HashSet<>(accepted);
        deferred.removeAll(retired);
        var events = new ArrayList<DomainEvent>();
        if (!deferred.isEmpty()) events.add(new LegacyMergeDeferred(cycle, deferred, reason));
        if (!retired.isEmpty()) events.add(new LegacyMergeRejected(mergeId(cycle), retired));
        append(view, actor, events);
    }

    private static Set<MutationId> stillAccepted(View view, Set<MutationId> candidates) {
        return candidates.stream().filter(id -> {
            var mutation = view.state().mutations().get(id);
            return mutation != null && mutation.status() == MutationStatus.ACCEPTED;
        }).collect(Collectors.toSet());
    }

    private static UUID mergeId(String cycle) {
        return UUID.nameUUIDFromBytes(("legacy-merge:" + cycle).getBytes(StandardCharsets.UTF_8));
    }

    private void append(View view, ActorId actor, List<DomainEvent> payloads) throws IOException {
        var journal = project.journal();
        var command = LegacyKernelIdentity.scopedId(UUID.randomUUID(), "command", "legacy-merge-outcome");
        var revision = view.state().revision();
        var events = new ArrayList<EventEnvelope>();
        var state = view.state();
        var reducer = new KernelEventReducer();
        for (var payload : payloads) {
            var event = new EventEnvelope(EventId.random(), command, project.projectId(), Optional.empty(),
                    state.revision() + 1, 1, payload.getClass().getSimpleName(), actor, Instant.now(), payload);
            state = reducer.apply(state, event);
            events.add(event);
        }
        if (journal.appendAtomically(command, revision, events) instanceof CommitResult.Conflict) {
            throw new IOException("Journal changed while recording a merge outcome");
        }
    }

    private View read(java.util.UUID projectId) throws IOException {
        var reducer = new KernelEventReducer();
        var state = KernelSnapshot.empty();
        var observations = new HashMap<EvidenceId, MutationEvaluationObserved>();
        var decisions = new HashMap<MutationId, Long>();
        var deferrals = new HashMap<MutationId, Integer>();
        for (var event : project.journal().readAfter(0, Integer.MAX_VALUE)) {
            if (event.payload() instanceof ProjectBootstrapped bootstrap
                    && !projectId.equals(bootstrap.projectId())) {
                throw new IOException("Staged merge belongs to a different project");
            }
            state = reducer.apply(state, event);
            if (event.payload() instanceof MutationEvaluationObserved observed) {
                observations.put(observed.evidence().id(), observed);
            }
            if (event.payload() instanceof MutationAccepted accepted) {
                decisions.put(accepted.mutationId(), event.sequence());
            }
            if (event.payload() instanceof LegacyMergeDeferred deferred) {
                deferred.candidates().forEach(id -> deferrals.merge(id, 1, Integer::sum));
            }
        }
        return new View(state, observations, decisions, deferrals);
    }

    public record Pending(MutationId mutation, SubgoalMetadata goal, Map<String, String> writes, Set<String> deletions) {}

    private record View(KernelSnapshot state, Map<EvidenceId, MutationEvaluationObserved> observations,
                        Map<MutationId, Long> decisions, Map<MutationId, Integer> deferrals) {}

    private boolean matches(LegacyMergeObserver.Staged staged, LegacyMergeObserver.Manifest manifest,
                            MutationEvaluationObserved observed, LegacyMergeObserver.Contribution actual) {
        var paths = new HashMap<ArtifactId, String>();
        actual.writes().keySet().forEach(path -> paths.put(artifact(staged, path), path));
        actual.deletions().forEach(path -> paths.put(artifact(staged, path), path));
        if (paths.size() != observed.proposal().changeSet().changes().size()) return false;
        for (var change : observed.proposal().changeSet().changes()) {
            var path = paths.get(change.artifactId());
            if (path == null) return false;
            boolean matches = switch (change) {
                case ArtifactCreation creation -> !manifest.baseline().containsKey(path)
                        && sameContent(actual.writes().get(path), creation.candidate().content());
                case ArtifactModification modification -> baseMatches(manifest, observed, path, modification.base())
                        && sameContent(actual.writes().get(path), modification.candidate().content());
                case ArtifactDeletion deletion -> actual.deletions().contains(path)
                        && baseMatches(manifest, observed, path, deletion.base());
            };
            if (!matches) return false;
        }
        return true;
    }

    private static ArtifactId artifact(
            LegacyMergeObserver.Staged staged, String path) {
        return CandidateManifestCapture.artifactIdentity(staged.project(), path);
    }

    private static boolean baseMatches(LegacyMergeObserver.Manifest manifest, MutationEvaluationObserved observed,
                                       String path, ArtifactReference expected) {
        var base = observed.baseline().get(path);
        return base != null && expected.equals(base.reference())
                && base.content().digest().value().equals(manifest.baseline().get(path));
    }

    private static boolean sameContent(ContentReference actual, ContentReference expected) {
        return actual != null && actual.id().equals(expected.id()) && actual.sizeBytes() == expected.sizeBytes();
    }

    record AcceptedContribution(MutationId mutation, EvidenceId evidence, long acceptanceRevision) {}
    record Witness(long journalRevision, Map<String, AcceptedContribution> matched, Set<String> unmatched) {}
}
