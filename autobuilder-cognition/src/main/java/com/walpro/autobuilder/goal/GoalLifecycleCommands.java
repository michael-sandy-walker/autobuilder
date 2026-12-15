package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.kernel.command.goal.AssessGoalCriterion;
import com.walpro.autobuilder.kernel.command.goal.FulfillGoal;
import com.walpro.autobuilder.kernel.command.goal.RecordGoalDisposition;
import com.walpro.autobuilder.kernel.command.goal.UpdateGoalDefinition;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.goal.AssessmentOutcome;
import com.walpro.autobuilder.kernel.domain.goal.CompletionCriterion;
import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;
import com.walpro.autobuilder.kernel.domain.goal.CriterionId;
import com.walpro.autobuilder.kernel.domain.goal.CriterionImportance;
import com.walpro.autobuilder.kernel.domain.goal.CriterionType;
import com.walpro.autobuilder.kernel.domain.goal.EvidenceRequirement;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.ScopedId;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.ProjectJournal;
/**
 * The goal lifecycle use cases: publish the planner's goal definitions, close a goal on current evidence, and record
 * a disposition. Each one is a kernel command; the kernel decides and the planner projects what it committed.
 */
@Component
public class GoalLifecycleCommands {
    private static final EvidenceType PUBLISHED_CHECK = new EvidenceType("autobuilder", "published-goal-check", 1);
    private static final CriterionType ACCEPTANCE = new CriterionType("autobuilder", "acceptance", 1);
    private static final CapabilityReference CHECK = new CapabilityReference(
            new CapabilityId("autobuilder", "published-goal-check"), new CapabilityVersion("1"));

    private final ProjectJournal journal;

    public GoalLifecycleCommands(ProjectJournal journal) {
        this.journal = journal;
    }

    /**
     * Publishes the definitions, parents first. A definition is resubmitted only when it or its parent link changed;
     * committed statuses are kept. Nothing happens before the project's journal exists.
     */
    public void define(Collection<GoalEntity> goals) throws IOException {
        if (goals.isEmpty()) return;
        journal.locked(session -> {
            var ids = goals.stream().map(GoalEntity::getId).collect(Collectors.toUnmodifiableSet());
            var remaining = new ArrayList<>(goals);
            var done = new HashSet<String>();
            var current = session.kernel().snapshot();
            while (!remaining.isEmpty()) {
                int count = remaining.size();
                for (var it = remaining.iterator(); it.hasNext();) {
                    var legacy = it.next();
                    if (legacy.getParentId() != null && ids.contains(legacy.getParentId())
                            && !done.contains(legacy.getParentId())) continue;
                    current = defineOne(session, legacy, current);
                    done.add(legacy.getId());
                    it.remove();
                }
                if (remaining.size() == count) throw new IOException("Cannot order cyclic goal definitions");
            }
            return null;
        });
    }

    /** @return the state after the definition, which is {@code current} when nothing changed */
    private KernelSnapshot defineOne(ProjectJournal.Session session, GoalEntity legacy, KernelSnapshot current)
            throws IOException {
        var goal = GoalEntityMapping.goal(session.projectId(), legacy);
        var previous = current.goals().get(goal.id());
        var previousCriteria = previous == null ? List.<CompletionCriterion>of() : previous.completionCriteria();
        var criteria = new ArrayList<CompletionCriterion>();
        for (var text : declaredCriteria(legacy)) criteria.add(criterion(goal.id(), text, previousCriteria));
        // A goal that declares no criteria is judged on its objective.
        if (criteria.isEmpty()) criteria.add(criterion(goal.id(), goal.specification().objective(), previousCriteria));
        var definition = new Goal(goal.id(), goal.parentGoalId(), goal.specification(), goal.constraints(), criteria,
                previous == null ? com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE : previous.status(),
                GoalEntityMapping.planning(legacy));
        // Early fenced imports encoded a subsumed goal as CANCELLED and OPTIONAL.
        var kind = previous != null && previous.status() == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CANCELLED
                && goal.status() == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED
                ? GoalRelationshipType.OPTIONAL_SUBGOAL : GoalEntityMapping.relationshipType(legacy);
        var relations = goal.parentGoalId().map(parent -> Set.of(new GoalRelationship(parent, goal.id(), kind)))
                .orElseGet(Set::of);
        if (definition.equals(previous) && parentLinks(current, goal.id()).equals(relations)) return current;
        var now = Instant.now();
        if (!(session.kernel().submit(new UpdateGoalDefinition(session.metadata(now), definition, relations, legacy.getId()),
                session.authority(now, "planning-definition")) instanceof SubmissionResult.Committed)) {
            throw new IOException("Kernel refused the definition of goal " + legacy.getId());
        }
        return session.kernel().snapshot();
    }

    private static List<String> declaredCriteria(GoalEntity legacy) {
        Object declared = legacy.getMetadata() == null ? null : legacy.getMetadata().get("acceptanceCriteria");
        if (!(declared instanceof Collection<?> values)) return List.of();
        return values.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(text -> !text.isBlank()).distinct().toList();
    }

    /** An unchanged criterion keeps its identity and stored text, so its evidence stays applicable. */
    private CompletionCriterion criterion(GoalId goal, String text, List<CompletionCriterion> previous) throws IOException {
        for (var existing : previous) if (existing.description().equals(text)) return existing;
        return new CompletionCriterion(new CriterionId(ScopedId.of(goal.value(), "criterion", text)), ACCEPTANCE, text,
                journal.storeText(text), new EvidenceRequirement(Set.of(PUBLISHED_CHECK), 1, false),
                CriterionImportance.REQUIRED);
    }

    private static Set<GoalRelationship> parentLinks(KernelSnapshot state, GoalId goal) {
        return state.goalRelationships().stream().filter(r -> r.target().equals(goal)
                        && (r.type() == GoalRelationshipType.REQUIRED_SUBGOAL || r.type() == GoalRelationshipType.OPTIONAL_SUBGOAL))
                .collect(Collectors.toSet());
    }

    /**
     * Closes a goal on current evidence: {@code check} judges the required criteria against the published tree, and
     * only an affirmative answer is recorded as assessments and submitted for fulfillment. The goal and the published
     * inputs must not change between the check and the submission.
     *
     * @return why the goal was not closed, or empty when it is fulfilled
     */
    public Optional<String> close(String plannerId, String rationale,
                                  BiPredicate<List<String>, Map<String, String>> check) throws IOException {
        return close(plannerId, rationale, "Confirmed against published inputs", check);
    }

    /** T4-MG: whether {@code inputs} are the published inputs now -- what an earlier observation can be evidence for. */
    public boolean arePublishedInputs(Map<String, String> inputs) throws IOException {
        if (inputs == null || inputs.isEmpty()) return false;
        var committed = journal.committed().orElse(null);
        return committed != null && inputs.equals(journal.publishedTree(committed).inputDigests());
    }

    /** As above, with what confirmed the criteria stated in each evidence record ({@code basis}: criterion). */
    public Optional<String> close(String plannerId, String rationale, String basis,
                                  BiPredicate<List<String>, Map<String, String>> check) throws IOException {
        return close(plannerId, rationale, basis, null, check);
    }

    /**
     * As above, for evidence observed earlier on the published tree (T4-MG): {@code observedOn} names the inputs the
     * observation was made on, and the goal closes only when they are the published inputs it is closed on. A look at
     * another revision -- or one tied to no inputs -- is not evidence for this one.
     */
    public Optional<String> close(String plannerId, String rationale, String basis, Map<String, String> observedOn,
                                  BiPredicate<List<String>, Map<String, String>> check) throws IOException {
        var before = journal.committed().orElse(null);
        if (before == null) return Optional.of("The project has no journal");
        var id = GoalEntityMapping.goalId(before.projectId(), plannerId);
        var goal = before.state().goals().get(id);
        if (goal == null) return Optional.of("Goal is missing from the journal");
        if (goal.status() == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED) return Optional.empty();
        var criteria = goal.requiredCriteria();
        if (criteria.isEmpty()) return Optional.of("Goal has no completion criteria");
        var published = journal.publishedTree(before);
        if (observedOn != null && (observedOn.isEmpty() || !observedOn.equals(published.inputDigests()))) {
            return Optional.of("The observation was not made on the published inputs");
        }
        if (!check.test(criteria.stream().map(CompletionCriterion::description).toList(), published.contents())) {
            return Optional.of("The published-tree check did not confirm every required criterion");
        }
        return journal.locked(session -> {
            var current = journal.committed().orElseThrow();
            if (!goal.equals(current.state().goals().get(id))
                    || !before.state().artifacts().equals(current.state().artifacts())
                    || !published.inputDigests().equals(journal.publishedTree(current).inputDigests())) {
                return Optional.of("The goal or published inputs changed during verification");
            }
            var versions = new HashMap<ArtifactId, ArtifactVersion>();
            current.state().artifacts().forEach((artifact, revision) ->
                    revision.currentVersion().ifPresent(version -> versions.put(artifact, version)));
            var evidenceIds = new HashSet<EvidenceId>();
            for (var criterion : criteria) {
                var now = Instant.now();
                var evidenceId = EvidenceId.random();
                var payload = journal.storeText(basis + ": " + criterion.description());
                var evidence = new Evidence(evidenceId, PUBLISHED_CHECK, new EvidenceSubject.GoalSubject(id), versions,
                        session.actor(), Optional.empty(), payload, now);
                var assessment = new CriterionAssessment(UUID.randomUUID(), id, criterion.id(),
                        criterion.specification().digest().value(), AssessmentOutcome.SATISFIED, versions,
                        Set.of(evidenceId), CHECK, session.actor(), "Published-tree criteria verification", now);
                var assessed = session.kernel().submit(new AssessGoalCriterion(session.metadata(now), assessment, evidence),
                        session.authority(now, "published-goal-verification"));
                if (assessed instanceof SubmissionResult.Denied denied) return Optional.of(denied.rejection().violations().toString());
                evidenceIds.add(evidenceId);
            }
            var now = Instant.now();
            var decided = session.kernel().submit(new FulfillGoal(session.metadata(now), id, evidenceIds, rationale),
                    session.authority(now, "goal-completion"));
            return decided instanceof SubmissionResult.Denied denied
                    ? Optional.of(denied.rejection().violations().toString()) : Optional.<String>empty();
        }).orElse(Optional.of("The project has no journal"));
    }

    /** Records a planning decision about a goal. A disposition the goal already reflects is not repeated. */
    public void dispose(String plannerId, GoalDisposition disposition, Collection<String> followUp, String rationale)
            throws IOException {
        journal.locked(session -> {
            var id = GoalEntityMapping.goalId(session.projectId(), plannerId);
            var targets = followUp.stream().map(source -> GoalEntityMapping.goalId(session.projectId(), source))
                    .collect(Collectors.toUnmodifiableSet());
            var state = session.kernel().snapshot();
            var current = state.goals().get(id);
            if (current != null && alreadyReflected(state, current.status(), id, disposition, targets)) return null;
            var now = Instant.now();
            var outcome = session.kernel().submit(new RecordGoalDisposition(session.metadata(now),
                            new GoalDispositionRecorded(id, GoalEntityMapping.kind(disposition), targets, rationale)),
                    session.authority(now, "planning-disposition"));
            if (outcome instanceof SubmissionResult.Denied denied) {
                throw new IOException("Kernel refused " + disposition + " for goal " + plannerId + ": " + denied.rejection());
            }
            return null;
        });
    }

    /**
     * T4-KO: brings each goal the journal holds back to the status it had at {@code revision}, for a checkpoint
     * restore. Decided by the user before building (2026-12-14): a goal created since is retired as rewound out,
     * since in the restored project it never existed; a goal fulfilled then but not now becomes or stays active --
     * nothing is closed again on evidence the restore brought back, the loop confirms it afresh.
     *
     * @return how many goals changed status
     */
    public int restoreStatusesTo(long revision, String point) throws IOException {
        var then = journal.goalStatusesAt(revision);
        var committed = journal.committed().orElseThrow(() -> new IOException("The project has no journal"));
        int changed = 0;
        for (var goal : committed.state().goals().values()) {
            String source = committed.sources().get(goal.id());
            if (source == null) continue;
            var before = then.get(goal.id());
            String rationale = before == null ? "rewound out by the restore to " + point
                    : "restored to its status at " + point;
            var steps = restoring(before, goal.status());
            for (var step : steps) dispose(source, step, List.of(), rationale);
            if (!steps.isEmpty()) changed++;
        }
        return changed;
    }

    /** The dispositions that take a goal from {@code now} back to {@code then}; null {@code then} = created since. */
    static List<GoalDisposition> restoring(com.walpro.autobuilder.kernel.domain.goal.GoalStatus then,
                                           com.walpro.autobuilder.kernel.domain.goal.GoalStatus now) {
        boolean openNow = now == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.CREATED
                || now == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE
                || now == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUSPENDED;
        if (then == null) {
            return now == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED
                    ? List.of() : List.of(GoalDisposition.SUBSUMED);
        }
        if (then == now) return List.of();
        return switch (then) {
            // Open then, or fulfilled then: open now (the loop confirms a fulfilled one again).
            case CREATED, ACTIVE, SUSPENDED, FULFILLED -> openNow ? List.of() : List.of(GoalDisposition.REOPENED);
            case FAILED -> openNow ? List.of(GoalDisposition.ABANDONED)
                    : List.of(GoalDisposition.REOPENED, GoalDisposition.ABANDONED);
            case SUBSUMED -> List.of(GoalDisposition.SUBSUMED);
            // No disposition cancels a goal; a goal cancelled then is retired like one covered by other work.
            case CANCELLED -> now == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED
                    ? List.of() : List.of(GoalDisposition.SUBSUMED);
        };
    }

    private static boolean alreadyReflected(KernelSnapshot state, com.walpro.autobuilder.kernel.domain.goal.GoalStatus status,
                                            GoalId id, GoalDisposition disposition, Set<GoalId> targets) {
        return switch (disposition) {
            case ABANDONED -> status == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED;
            case SUBSUMED -> status == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED;
            case REOPENED -> status == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE;
            case DELEGATED, GRADUATED -> status == com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED
                    && !targets.isEmpty() && targets.stream().allMatch(target -> state.goalRelationships()
                    .contains(new GoalRelationship(id, target, GoalRelationshipType.REFINES)));
            case REGROUNDED -> false;
        };
    }

    /**
     * A committed goal as the planner records it.
     *
     * @param decidedAt when its status last changed, or null when it never changed
     */
    public record CommittedGoal(String source, String parent, boolean root, String description, List<String> criteria,
                                boolean optional, GoalStatus status, Instant decidedAt, String rationale,
                                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning planning) {}

    /** One committed goal, by the planner's id; empty when the journal does not hold it. */
    public Optional<CommittedGoal> committedGoal(String source, Collection<? extends GoalView> loaded) throws IOException {
        return committedGoals(loaded).stream().filter(goal -> goal.source().equals(source)).findFirst();
    }

    /**
     * The committed goals, keyed by the planner's ids. {@code loaded} recovers the keys of goals that early imports
     * stored without them.
     */
    public List<CommittedGoal> committedGoals(Collection<? extends GoalView> loaded) throws IOException {
        var committed = journal.committed().orElse(null);
        if (committed == null) return List.of();
        var sources = new LinkedHashMap<>(committed.sources());
        for (var goal : loaded) {
            var id = GoalEntityMapping.goalId(committed.projectId(), goal.getId());
            if (committed.state().containsGoal(id)) sources.putIfAbsent(id, goal.getId());
        }
        var result = new ArrayList<CommittedGoal>();
        sources.forEach((id, source) -> {
            var goal = committed.state().goals().get(id);
            if (!id.equals(committed.rootGoalId()) && goal.parentGoalId().filter(sources::containsKey).isEmpty()) return;
            var change = committed.statusChanges().get(id);
            boolean optional = committed.state().goalRelationships().stream().anyMatch(relationship ->
                    relationship.target().equals(id) && relationship.type() == GoalRelationshipType.OPTIONAL_SUBGOAL);
            result.add(new CommittedGoal(source, goal.parentGoalId().map(sources::get).orElse(null),
                    id.equals(committed.rootGoalId()), goal.specification().objective(),
                    goal.completionCriteria().stream().map(CompletionCriterion::description).toList(), optional,
                    GoalEntityMapping.plannerStatus(goal.status()), change == null ? null : change.at(),
                    change == null ? null : change.reason(), goal.planning()));
        });
        return List.copyOf(result);
    }
}
