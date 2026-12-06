package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.goal.UpdateGoalDefinition;
import com.walpro.autobuilder.kernel.command.goal.AssessGoalCriterion;
import com.walpro.autobuilder.kernel.command.goal.FulfillGoal;
import com.walpro.autobuilder.kernel.command.goal.RecordGoalDisposition;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.handler.goal.GoalCommandHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import static com.walpro.autobuilder.capability.adapter.LegacyKernelIdentity.scopedId;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Imports current planning definitions in parent order without rewriting committed lifecycle state. */
@Component
@ConditionalOnProperty(name = "autobuilder.kernel.fenced-publication-enabled", havingValue = "true")
public final class LegacyGoalDefinitions {
    private static final Permission DEFINE = new Permission("autobuilder", "define-project-goal");
    private static final EvidenceType LIVE_CHECK = new EvidenceType("autobuilder", "published-goal-check", 1);

    private final LegacyProjectKernel project;

    public LegacyGoalDefinitions(LegacyProjectKernel project) {
        this.project = project;
    }

    public void synchronize(Collection<GoalEntity> goals) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            if (journal.readAfter(0, 1).isEmpty() || goals.isEmpty()) return null;
            var session = session(journal);
            var id = session.projectId();
            var runtime = session.runtime();
            var worker = session.worker();
            var store = project.contentStore();
            var remaining = new ArrayList<>(goals);
            var current = runtime.snapshot();
            var done = new HashSet<String>();
            var ids = goals.stream().map(GoalEntity::getId).collect(Collectors.toUnmodifiableSet());
            while (!remaining.isEmpty()) {
                int count = remaining.size();
                for (var it = remaining.iterator(); it.hasNext();) {
                    var legacy = it.next();
                    if (legacy.getParentId() != null && ids.contains(legacy.getParentId())
                            && !done.contains(legacy.getParentId())) continue;
                    var goal = LegacyProjectImport.goal(id, legacy);
                    var previous = current.goals().get(goal.id());
                    var criteria = new ArrayList<CompletionCriterion>();
                    Object declared = legacy.getMetadata() == null ? null : legacy.getMetadata().get("acceptanceCriteria");
                    if (declared instanceof Collection<?> values) {
                        values.stream().filter(String.class::isInstance).map(String.class::cast).filter(s -> !s.isBlank()).distinct()
                                .forEach(text -> criteria.add((previous == null ? List.<CompletionCriterion>of() : previous.completionCriteria())
                                        .stream().filter(c -> c.description().equals(text)).findFirst().orElseGet(() -> new CompletionCriterion(
                                        new CriterionId(scopedId(goal.id().value(), "criterion", text)),
                                        new CriterionType("autobuilder", "acceptance", 1), text,
                                        store.store(new ByteArrayInputStream(text.getBytes(UTF_8)), "text/plain"),
                                        new EvidenceRequirement(Set.of(LIVE_CHECK), 1, false), CriterionImportance.REQUIRED))));
                    }
                    if (criteria.isEmpty()) {
                        var text = goal.specification().objective();
                        criteria.add(previous == null ? criterion(goal.id(), text) : previous.completionCriteria().stream()
                                .filter(c -> c.description().equals(text)).findFirst().orElseGet(() -> criterion(goal.id(), text)));
                    }
                    var definition = new Goal(goal.id(), goal.parentGoalId(), goal.specification(), goal.constraints(), criteria,
                            previous == null ? GoalStatus.ACTIVE : previous.status());
                    // Early fenced imports encoded a legacy subsumption as CANCELLED and OPTIONAL.
                    var kind = previous != null && previous.status() == GoalStatus.CANCELLED
                            && goal.status() == GoalStatus.SUBSUMED ? GoalRelationshipType.OPTIONAL_SUBGOAL
                            : LegacyProjectImport.relationshipType(legacy);
                    var relations = goal.parentGoalId().map(parent -> Set.of(new GoalRelationship(parent, goal.id(), kind)))
                            .orElseGet(Set::of);
                    if (!definition.equals(previous) || !current.goalRelationships().stream()
                            .filter(r -> r.target().equals(goal.id()) && (r.type() == GoalRelationshipType.REQUIRED_SUBGOAL
                                    || r.type() == GoalRelationshipType.OPTIONAL_SUBGOAL))
                            .collect(Collectors.toSet()).equals(relations)) {
                        var now = Instant.now();
                        var metadata = new CommandMetadata(UUID.randomUUID(), id, null, current.revision(), now);
                        if (!(runtime.submit(new UpdateGoalDefinition(metadata, definition, relations, legacy.getId()),
                                new AuthorityContext(worker, now, "legacy-planning-definition")) instanceof SubmissionResult.Committed)) {
                            throw new IOException("Kernel refused the definition of goal " + legacy.getId());
                        }
                        current = runtime.snapshot();
                    }
                    done.add(legacy.getId());
                    it.remove();
                }
                if (remaining.size() == count) throw new IOException("Cannot order cyclic legacy goal definitions");
            }
            return null;
        });
    }
    private CompletionCriterion criterion(GoalId id, String text) {
        try {
            return new CompletionCriterion(new CriterionId(scopedId(id.value(), "criterion", text)),
                    new CriterionType("autobuilder", "acceptance", 1), text,
                    project.contentStore().store(new ByteArrayInputStream(text.getBytes(UTF_8)), "text/plain"),
                    new EvidenceRequirement(Set.of(LIVE_CHECK), 1, false), CriterionImportance.REQUIRED);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Confirms the goal against a fixed published tree and projects only a committed decision. */
    public Optional<String> fulfill(String legacyId, String rationale,
                                    BiPredicate<List<String>, Map<String, String>> check) throws IOException {
        var before = project.view();
        var id = new GoalId(scopedId(before.projectId(), "goal", legacyId));
        var goal = before.state().goals().get(id);
        if (goal == null) return Optional.of("Goal is missing from the journal");
        if (goal.status() == GoalStatus.FULFILLED) return Optional.empty();
        var criteria = goal.requiredCriteria();
        if (criteria.isEmpty()) return Optional.of("Goal has no completion criteria");
        var inputs = project.checkPublishedInputs(before);
        if (!check.test(criteria.stream().map(CompletionCriterion::description).toList(),
                project.publishedFileContents(before))) {
            return Optional.of("The published-tree check did not confirm every required criterion");
        }

        var journal = project.journal();
        return journal.withWriteLock(() -> {
            var current = project.view();
            if (!goal.equals(current.state().goals().get(id)) || !before.state().artifacts().equals(current.state().artifacts())
                    || !inputs.equals(project.checkPublishedInputs(current))) {
                return Optional.of("The goal or published inputs changed during verification");
            }
            var session = session(journal);
            var versions = new HashMap<ArtifactId, ArtifactVersion>();
            current.state().artifacts().forEach((artifact, revision) ->
                    revision.currentVersion().ifPresent(version -> versions.put(artifact, version)));
            var evidenceIds = new HashSet<EvidenceId>();
            var capability = new CapabilityReference(new CapabilityId("autobuilder", "published-goal-check"),
                    new CapabilityVersion("1"));
            for (var criterion : criteria) {
                var now = Instant.now();
                var evidenceId = EvidenceId.random();
                var payload = project.contentStore().store(new ByteArrayInputStream(
                        ("Confirmed against published inputs: " + criterion.description()).getBytes(UTF_8)), "text/plain");
                var evidence = new Evidence(evidenceId, LIVE_CHECK, new EvidenceSubject.GoalSubject(id), versions,
                        session.worker(), Optional.empty(), payload, now);
                var assessment = new CriterionAssessment(UUID.randomUUID(), id, criterion.id(), criterion.specification().digest().value(),
                        AssessmentOutcome.SATISFIED, versions, Set.of(evidenceId), capability, session.worker(),
                        "Published-tree criteria verification", now);
                var assessed = session.runtime().submit(new AssessGoalCriterion(metadata(session, now), assessment, evidence),
                        new AuthorityContext(session.worker(), now, "published-goal-verification"));
                if (assessed instanceof SubmissionResult.Denied denied) return Optional.of(denied.rejection().violations().toString());
                evidenceIds.add(evidenceId);
            }
            var now = Instant.now();
            var decided = session.runtime().submit(new FulfillGoal(metadata(session, now), id, evidenceIds, rationale),
                    new AuthorityContext(session.worker(), now, "goal-completion"));
            return decided instanceof SubmissionResult.Denied denied
                    ? Optional.of(denied.rejection().violations().toString()) : Optional.empty();
        });
    }

    public void recordDisposition(String legacyId, com.walpro.autobuilder.goal.GoalDisposition decision,
                                  Collection<String> followUp, String rationale) throws IOException {
        var kind = switch (decision) {
            case DELEGATED -> GoalDispositionRecorded.Kind.DELEGATED;
            case GRADUATED -> GoalDispositionRecorded.Kind.GRADUATED;
            case SUBSUMED -> GoalDispositionRecorded.Kind.SUBSUMED;
            case ABANDONED -> GoalDispositionRecorded.Kind.ABANDONED;
            case REOPENED -> GoalDispositionRecorded.Kind.REOPENED;
            case REGROUNDED -> GoalDispositionRecorded.Kind.REGROUNDED;
        };
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var session = session(journal);
            var id = new GoalId(scopedId(session.projectId(), "goal", legacyId));
            var targets = followUp.stream().map(source -> new GoalId(scopedId(session.projectId(), "goal", source)))
                    .collect(Collectors.toUnmodifiableSet());
            var snapshot = session.runtime().snapshot();
            var current = snapshot.goals().get(id);
            if (current != null && switch (kind) {
                case ABANDONED -> current.status() == GoalStatus.FAILED;
                case SUBSUMED -> current.status() == GoalStatus.SUBSUMED;
                case REOPENED -> current.status() == GoalStatus.ACTIVE;
                case DELEGATED, GRADUATED -> current.status() == GoalStatus.SUBSUMED && !targets.isEmpty()
                        && targets.stream().allMatch(target -> snapshot.goalRelationships()
                        .contains(new GoalRelationship(id, target, GoalRelationshipType.REFINES)));
                case REGROUNDED -> false;
            }) return null;
            var now = Instant.now();
            var disposition = new GoalDispositionRecorded(id, kind, targets, rationale);
            var outcome = session.runtime().submit(new RecordGoalDisposition(metadata(session, now), disposition),
                    new AuthorityContext(session.worker(), now, "legacy-planning-disposition"));
            if (outcome instanceof SubmissionResult.Denied denied) {
                throw new IOException("Kernel refused " + kind + " for goal " + legacyId + ": " + denied.rejection());
            }
            return null;
        });
    }

    public record PublishedGoal(String source, String parent, boolean root, String description, List<String> criteria,
                                boolean optional, com.walpro.autobuilder.goal.GoalStatus status,
                                Instant decidedAt, String rationale) {}

    /** Replays committed goals, retaining the source keys used by the legacy tree and its graph. */
    public List<PublishedGoal> publishedGoals(Collection<GoalEntity> loadedGoals) throws IOException {
        if (project.journal().readAfter(0, 1).isEmpty()) return List.of();
        var view = project.view();
        var sources = new LinkedHashMap<>(view.goalSources());
        // Pre-cutover imports only stored the scoped IDs. Recover the keys from any views still available.
        for (var loaded : loadedGoals) {
            var id = new GoalId(scopedId(view.projectId(), "goal", loaded.getId()));
            if (view.state().containsGoal(id)) sources.putIfAbsent(id, loaded.getId());
        }
        var result = new ArrayList<PublishedGoal>();
        sources.forEach((id, source) -> {
            var goal = view.state().goals().get(id);
            if (!id.equals(view.rootGoalId()) && goal.parentGoalId().filter(sources::containsKey).isEmpty()) return;
            var transition = view.goalTransitions().get(id);
            var status = switch (goal.status()) {
                case ACTIVE, CREATED, SUSPENDED -> com.walpro.autobuilder.goal.GoalStatus.ACTIVE;
                case FULFILLED -> com.walpro.autobuilder.goal.GoalStatus.COMPLETED;
                case FAILED -> com.walpro.autobuilder.goal.GoalStatus.GIVEN_UP;
                case SUBSUMED, CANCELLED -> com.walpro.autobuilder.goal.GoalStatus.SUBSUMED;
            };
            boolean optional = view.state().goalRelationships().stream().anyMatch(relationship ->
                    relationship.target().equals(id) && relationship.type() == GoalRelationshipType.OPTIONAL_SUBGOAL);
            result.add(new PublishedGoal(source, goal.parentGoalId().map(sources::get).orElse(null), id.equals(view.rootGoalId()),
                    goal.specification().objective(), goal.completionCriteria().stream().map(CompletionCriterion::description).toList(),
                    optional, status, transition == null ? null : transition.at(),
                    transition == null ? null : transition.rationale()));
        });
        return List.copyOf(result);
    }

    private CommandMetadata metadata(Session session, Instant at) {
        return new CommandMetadata(UUID.randomUUID(), session.projectId(), null, session.runtime().snapshot().revision(), at);
    }

    private record Session(UUID projectId, ActorId worker, KernelSubmissionService runtime) {}

    private Session session(FileEventJournal journal) throws IOException {
        var initial = journal.readAfter(0, 1);
        if (initial.isEmpty()) throw new IOException("Goal journal is not initialized");
        var view = project.view();
        var id = view.projectId();
        var worker = new ActorId(scopedId(id, "actor", DEFINE.operation()));
        var resource = new ResourceReference("project-goals", id.toString());
        if (!view.state().actors().containsKey(worker)) {
            var bootstrap = initial.getFirst().actor();
            var command = scopedId(id, "command", "enable-goal-definition");
            var now = Instant.now();
            long revision = view.state().revision();
            var actor = new ActorRegistered(new Actor(worker, "Goal definition adapter", ActorType.SERVICE, Set.of(), true));
            var grant = new AuthorityGranted(new AuthorityGrant(new GrantId(scopedId(id, "grant", DEFINE.operation())),
                    worker, bootstrap, DEFINE, new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX));
            journal.appendAtomically(command, revision, List.of(
                    EventEnvelope.current(EventId.random(), command, id, Optional.empty(),
                            revision + 1, bootstrap, now, actor),
                    EventEnvelope.current(EventId.random(), command, id, Optional.empty(),
                            revision + 2, bootstrap, now, grant)));
        }
        var runtime = new KernelSubmissionService(KernelSnapshot.empty(), journal,
                new AuthorityVerifier((command, revision) -> Optional.of(List.of(new AccessRequirement(DEFINE, resource)))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), GoalCommandHandlers.all());
        return new Session(id, worker, runtime);
    }

}
