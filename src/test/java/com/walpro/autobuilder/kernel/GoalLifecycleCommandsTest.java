package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.authority.AccessRequirement;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.goal.*;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;
import com.walpro.autobuilder.kernel.handler.goal.GoalCommandHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class GoalLifecycleCommandsTest {
    @TempDir Path directory;
    private final ActorId actor = ActorId.random();
    private final UUID project = UUID.randomUUID();
    private final Instant now = Instant.EPOCH.plusSeconds(1);
    private final EvidenceType type = new EvidenceType("test", "observed-criterion", 1);

    @Test
    void rootRequiresCurrentEvidenceAndAFulfilledRequiredChildAcrossReopen() {
        var kernel = kernel();
        var root = GoalId.random();
        var child = GoalId.random();
        var original = criterion(CriterionId.random(), "original root criterion");
        var replacement = criterion(original.id(), "new root criterion");
        var childCriterion = criterion(CriterionId.random(), "child criterion");
        define(kernel, root, null, original);
        define(kernel, child, root, childCriterion);
        var priorRootEvidence = assess(kernel, root, original, AssessmentOutcome.SATISFIED);
        assertThat(fulfill(kernel, root, priorRootEvidence)).isInstanceOf(SubmissionResult.Denied.class);
        define(kernel, root, null, replacement);
        var childEvidence = assess(kernel, child, childCriterion, AssessmentOutcome.SATISFIED);
        assertThat(fulfill(kernel, child, childEvidence)).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(fulfill(kernel, root, priorRootEvidence)).isInstanceOf(SubmissionResult.Denied.class);

        var reopened = kernel();
        assertThat(reopened.snapshot().goals().get(child).status()).isEqualTo(GoalStatus.FULFILLED);
        var positive = assess(reopened, root, replacement, AssessmentOutcome.SATISFIED);
        var negative = assess(reopened, root, replacement, AssessmentOutcome.NOT_SATISFIED);
        assertThat(fulfill(reopened, root, positive)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(fulfill(reopened, root, negative)).isInstanceOf(SubmissionResult.Denied.class);
        var fresh = assess(reopened, root, replacement, AssessmentOutcome.SATISFIED);
        assertThat(fulfill(reopened, root, fresh)).isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel().snapshot().goals().get(root).status()).isEqualTo(GoalStatus.FULFILLED);

        assertThat(submit(reopened, metadata -> new RecordGoalDisposition(metadata,
                new GoalDispositionRecorded(root, GoalDispositionRecorded.Kind.REOPENED, Set.of(), "new work"))))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(fulfill(reopened, root, fresh)).isInstanceOf(SubmissionResult.Denied.class);
    }

    @Test
    void changingARequiredChildReopensItsClosureAndTheFulfilledRootOnReplay() {
        var kernel = kernel();
        var root = GoalId.random();
        var child = GoalId.random();
        var rootCriterion = criterion(CriterionId.random(), "root requirement");
        var childCriterion = criterion(CriterionId.random(), "original child requirement");
        define(kernel, root, null, rootCriterion);
        define(kernel, child, root, childCriterion);
        assertThat(fulfill(kernel, child, assess(kernel, child, childCriterion, AssessmentOutcome.SATISFIED)))
                .isInstanceOf(SubmissionResult.Committed.class);
        var priorRootEvidence = assess(kernel, root, rootCriterion, AssessmentOutcome.SATISFIED);
        assertThat(fulfill(kernel, root, priorRootEvidence)).isInstanceOf(SubmissionResult.Committed.class);

        define(kernel, child, root, criterion(childCriterion.id(), "revised child requirement"));

        var resumed = kernel();
        assertThat(resumed.snapshot().goals().get(root).status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(resumed.snapshot().goals().get(child).status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(resumed.snapshot().assessments()).isEmpty();
        assertThat(fulfill(resumed, root, priorRootEvidence)).isInstanceOf(SubmissionResult.Denied.class);
    }

    @Test
    void anAbandonedGoalNeitherClosesOnItsEarlierEvidenceNorTakesFollowUpUntilReopened() {
        var kernel = kernel();
        var root = GoalId.random();
        var child = GoalId.random();
        var followUp = GoalId.random();
        var requirement = criterion(CriterionId.random(), "child requirement");
        define(kernel, root, null, criterion(CriterionId.random(), "root requirement"));
        define(kernel, child, root, requirement);
        define(kernel, followUp, root, criterion(CriterionId.random(), "follow-up requirement"));
        var earlier = assess(kernel, child, requirement, AssessmentOutcome.SATISFIED);

        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.ABANDONED, Set.of()))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(fulfill(kernel, child, earlier)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.GRADUATED, Set.of(followUp)))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.REGROUNDED, Set.of()))
                .isInstanceOf(SubmissionResult.Denied.class);

        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.REOPENED, Set.of()))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel().snapshot().goals().get(child).status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(fulfill(kernel, child, assess(kernel, child, requirement, AssessmentOutcome.SATISFIED)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.SUBSUMED, Set.of()))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.SUBSUMED, Set.of()))
                .isInstanceOf(SubmissionResult.Denied.class);
    }

    @Test
    void aDispositionThatMovesAGoalJournalsItsStatusEventAndAReEntryJournalsNone() throws Exception {
        var kernel = kernel();
        var root = GoalId.random();
        var child = GoalId.random();
        define(kernel, root, null, criterion(CriterionId.random(), "root requirement"));
        define(kernel, child, root, criterion(CriterionId.random(), "child requirement"));

        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.REGROUNDED, Set.of()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, committed ->
                        assertThat(committed.events()).extracting(EventEnvelope::eventType)
                                .containsExactly("GoalDispositionRecorded"));
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.ABANDONED, Set.of()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, committed ->
                        assertThat(committed.events()).extracting(EventEnvelope::eventType)
                                .containsExactly("GoalDispositionRecorded", "GoalFailed"));
        assertThat(kernel().snapshot().goals().get(child).status()).isEqualTo(GoalStatus.FAILED);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.REOPENED, Set.of()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, committed ->
                        assertThat(committed.events()).extracting(EventEnvelope::eventType)
                                .containsExactly("GoalDispositionRecorded", "GoalActivated"));
        assertThat(kernel().snapshot().goals().get(child).status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(dispose(kernel, child, GoalDispositionRecorded.Kind.SUBSUMED, Set.of()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, committed ->
                        assertThat(committed.events()).extracting(EventEnvelope::eventType)
                                .containsExactly("GoalDispositionRecorded", "GoalSubsumed"));
        assertThat(kernel().snapshot().goals().get(child).status()).isEqualTo(GoalStatus.SUBSUMED);
    }

    @Test
    void reopeningARequiredChildReopensTheFulfilledGoalsThatReliedOnIt() {
        var kernel = kernel();
        var root = GoalId.random();
        var feature = GoalId.random();
        var part = GoalId.random();
        var rootCriterion = criterion(CriterionId.random(), "root requirement");
        var featureCriterion = criterion(CriterionId.random(), "feature requirement");
        var partCriterion = criterion(CriterionId.random(), "part requirement");
        define(kernel, root, null, rootCriterion);
        define(kernel, feature, root, featureCriterion);
        define(kernel, part, feature, partCriterion);
        for (var goal : List.of(part, feature, root)) {
            var criterion = goal == part ? partCriterion : goal == feature ? featureCriterion : rootCriterion;
            assertThat(fulfill(kernel, goal, assess(kernel, goal, criterion, AssessmentOutcome.SATISFIED)))
                    .isInstanceOf(SubmissionResult.Committed.class);
        }

        assertThat(dispose(kernel, part, GoalDispositionRecorded.Kind.REOPENED, Set.of()))
                .isInstanceOfSatisfying(SubmissionResult.Committed.class, committed ->
                        assertThat(committed.events()).extracting(EventEnvelope::eventType).containsExactly(
                                "GoalDispositionRecorded", "GoalActivated",
                                "GoalDispositionRecorded", "GoalActivated",
                                "GoalDispositionRecorded", "GoalActivated"));
        var goals = kernel().snapshot().goals();
        assertThat(List.of(part, feature, root)).allSatisfy(goal ->
                assertThat(goals.get(goal).status()).isEqualTo(GoalStatus.ACTIVE));
    }

    private SubmissionResult dispose(KernelSubmissionService kernel, GoalId goal, GoalDispositionRecorded.Kind kind,
                                     Set<GoalId> followUp) {
        return submit(kernel, metadata -> new RecordGoalDisposition(metadata,
                new GoalDispositionRecorded(goal, kind, followUp, kind.name())));
    }

    private KernelSubmissionService kernel() {
        var permission = new Permission("test", "manage-goal");
        var resource = new ResourceReference("test-project", project.toString());
        var id = new GrantId(actor.value());
        var grant = new AuthorityGrant(id, actor, actor, permission, new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX);
        var seed = new KernelSnapshot(0, Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of(), Map.of(),
                Map.of(), Map.of(), Map.of(), Map.of(actor, new Actor(actor, "test", ActorType.SERVICE, Set.of(), true)),
                Map.of(id, grant), Set.of());
        return new KernelSubmissionService(seed, new FileEventJournal(directory.resolve("journal.json")),
                new AuthorityVerifier((command, revision) -> Optional.of(List.of(new AccessRequirement(permission, resource)))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), GoalCommandHandlers.all());
    }

    private void define(KernelSubmissionService kernel, GoalId id, GoalId parent, CompletionCriterion criterion) {
        var goal = new Goal(id, Optional.ofNullable(parent), new GoalSpecification("goal", "objective", Set.of(), List.of()),
                List.of(), List.of(criterion), GoalStatus.ACTIVE);
        var relations = parent == null ? Set.<GoalRelationship>of()
                : Set.of(new GoalRelationship(parent, id, GoalRelationshipType.REQUIRED_SUBGOAL));
        assertThat(submit(kernel, metadata -> new UpdateGoalDefinition(metadata, goal, relations, id.toString())))
                .isInstanceOf(SubmissionResult.Committed.class);
    }

    private CompletionCriterion criterion(CriterionId id, String text) {
        return new CompletionCriterion(id, new CriterionType("test", "criterion", 1), text,
                new FileContentStore(directory.resolve("content")).store(
                        new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), "text/plain"),
                new EvidenceRequirement(Set.of(type), 1, false), CriterionImportance.REQUIRED);
    }

    private EvidenceId assess(KernelSubmissionService kernel, GoalId goal, CompletionCriterion criterion, AssessmentOutcome outcome) {
        var id = EvidenceId.random();
        var evidence = new Evidence(id, type, new EvidenceSubject.GoalSubject(goal), Map.of(), actor, Optional.empty(),
                criterion.specification(), now);
        var assessment = new CriterionAssessment(UUID.randomUUID(), goal, criterion.id(), criterion.specification().digest().value(),
                outcome, Map.of(), Set.of(id), new CapabilityReference(new CapabilityId("test", "check"), new CapabilityVersion("1")),
                actor, "fixture assessment", now);
        assertThat(submit(kernel, metadata -> new AssessGoalCriterion(metadata, assessment, evidence)))
                .isInstanceOf(SubmissionResult.Committed.class);
        return id;
    }

    private SubmissionResult fulfill(KernelSubmissionService kernel, GoalId id, EvidenceId evidence) {
        return submit(kernel, metadata -> new FulfillGoal(metadata, id, Set.of(evidence), "verified goal"));
    }

    private SubmissionResult submit(KernelSubmissionService kernel, Function<CommandMetadata, KernelCommand> command) {
        return kernel.submit(command.apply(new CommandMetadata(UUID.randomUUID(), project, null, kernel.snapshot().revision(), now)),
                new AuthorityContext(actor, now, "test"));
    }
}
