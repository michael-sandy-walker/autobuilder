package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.run.ProjectJournal;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.domain.authority.Actor;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.ResourceReference;
import com.walpro.autobuilder.kernel.domain.authority.ResourceScope;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.handler.goal.GoalCommandHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;
import static java.nio.charset.StandardCharsets.UTF_8;

/** The project's file journal as the goal use cases see it, with the goal actor provisioned on first use. */
@Component
public final class KernelProjectJournal implements ProjectJournal {
    private static final Permission DEFINE = new Permission("autobuilder", "define-project-goal");

    private final ProjectKernel project;

    public KernelProjectJournal(ProjectKernel project) {
        this.project = project;
    }

    @Override
    public Optional<Committed> committed() throws IOException {
        if (project.journal().readAfter(0, 1).isEmpty()) return Optional.empty();
        var view = project.view();
        var changes = new HashMap<com.walpro.autobuilder.kernel.domain.goal.GoalId, StatusChange>();
        view.goalTransitions().forEach((id, change) -> changes.put(id, new StatusChange(change.at(), change.rationale())));
        return Optional.of(new Committed(view.projectId(), view.rootGoalId(), view.state(), view.goalSources(), changes));
    }

    @Override
    public Map<com.walpro.autobuilder.kernel.domain.goal.GoalId, com.walpro.autobuilder.kernel.domain.goal.GoalStatus>
            goalStatusesAt(long revision) throws IOException {
        var statuses = new HashMap<com.walpro.autobuilder.kernel.domain.goal.GoalId,
                com.walpro.autobuilder.kernel.domain.goal.GoalStatus>();
        project.viewAt(revision).state().goals().forEach((id, goal) -> statuses.put(id, goal.status()));
        return statuses;
    }

    @Override
    public PublishedTree publishedTree(Committed committed) throws IOException {
        var view = project.view();
        if (view.state().revision() != committed.state().revision()) {
            throw new IOException("The journal moved on since the state being checked");
        }
        return new PublishedTree(project.checkPublishedInputs(view), project.publishedFileContents(view));
    }

    @Override
    public <T> Optional<T> locked(Work<T> work) throws IOException {
        var journal = project.journal();
        return Optional.ofNullable(journal.withWriteLock(() -> {
            if (journal.readAfter(0, 1).isEmpty()) return null;
            return Optional.ofNullable(work.run(session()));
        })).flatMap(result -> result);
    }

    @Override
    public ContentReference storeText(String text) throws IOException {
        return project.contentStore().store(new ByteArrayInputStream(text.getBytes(UTF_8)), "text/plain");
    }

    /** The goal actor of this project, registered and granted on first use. Called under the write lock. */
    private Session session() throws IOException {
        var journal = project.journal();
        var initial = journal.readAfter(0, 1);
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
                    EventEnvelope.current(EventId.random(), command, id, Optional.empty(), revision + 1, bootstrap, now, actor),
                    EventEnvelope.current(EventId.random(), command, id, Optional.empty(), revision + 2, bootstrap, now, grant)));
        }
        var kernel = new KernelSubmissionService(KernelSnapshot.empty(), journal,
                new AuthorityVerifier((command, revision) -> Optional.of(List.of(new AccessRequirement(DEFINE, resource)))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), GoalCommandHandlers.all());
        return new Session(id, worker, kernel);
    }
}
