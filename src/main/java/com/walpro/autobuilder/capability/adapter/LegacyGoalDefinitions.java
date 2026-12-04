package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.goal.UpdateGoalDefinition;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.handler.goal.GoalCommandHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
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
            var initial = journal.readAfter(0, 1);
            if (initial.isEmpty() || goals.isEmpty()) return null;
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
                        new EventEnvelope(EventId.random(), command, id, Optional.empty(), revision + 1, 1, "ActorRegistered", bootstrap, now, actor),
                        new EventEnvelope(EventId.random(), command, id, Optional.empty(), revision + 2, 1, "AuthorityGranted", bootstrap, now, grant)));
            }
            var runtime = new KernelSubmissionService(KernelSnapshot.empty(), journal,
                    new AuthorityVerifier((command, revision) -> Optional.of(List.of(new AccessRequirement(DEFINE, resource)))),
                    new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), GoalCommandHandlers.all());
            var store = project.contentStore();
            var remaining = new ArrayList<>(goals);
            var current = runtime.snapshot();
            var definitions = new HashMap<>(current.goals());
            var done = new HashSet<String>();
            var ids = goals.stream().map(GoalEntity::getId).collect(Collectors.toUnmodifiableSet());
            while (!remaining.isEmpty()) {
                int count = remaining.size();
                for (var it = remaining.iterator(); it.hasNext();) {
                    var legacy = it.next();
                    if (legacy.getParentId() != null && ids.contains(legacy.getParentId())
                            && !done.contains(legacy.getParentId())) continue;
                    var goal = LegacyProjectImport.goal(id, legacy);
                    var previous = definitions.get(goal.id());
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
                    var definition = new Goal(goal.id(), goal.parentGoalId(), goal.specification(), goal.constraints(), criteria,
                            previous == null ? GoalStatus.ACTIVE : previous.status());
                    var kind = legacy.getMetadata() != null && GoalPlannerService.SUBGOAL_ORIGIN_EXTRA.equals(
                            legacy.getMetadata().get(GoalPlannerService.SUBGOAL_ORIGIN_KEY))
                            ? GoalRelationshipType.OPTIONAL_SUBGOAL : GoalRelationshipType.REQUIRED_SUBGOAL;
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
                        definitions.put(goal.id(), definition);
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
}
