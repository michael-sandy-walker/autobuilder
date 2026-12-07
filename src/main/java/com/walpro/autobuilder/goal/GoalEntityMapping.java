package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.kernel.domain.ScopedId;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationshipType;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Translates between the planner's {@link GoalEntity} and the kernel's {@link Goal}. It exists while the planner keeps
 * its own goal records; the journal identifies a planner goal by its id, scoped to the project.
 */
public final class GoalEntityMapping {
    private GoalEntityMapping() {}

    public static GoalId goalId(UUID project, String source) {
        return new GoalId(ScopedId.of(project, "goal", source));
    }

    /** The goal without criteria, in the planner's status. */
    public static Goal goal(UUID project, GoalEntity entry) {
        var parent = Optional.ofNullable(entry.getParentId()).map(value -> goalId(project, value));
        var status = switch (entry.getStatus()) {
            case ACTIVE -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.ACTIVE;
            case COMPLETED -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FULFILLED;
            case GIVEN_UP -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.FAILED;
            case SUBSUMED -> com.walpro.autobuilder.kernel.domain.goal.GoalStatus.SUBSUMED;
        };
        return new Goal(goalId(project, entry.getId()), parent, specification(entry.getDescription()), List.of(), List.of(), status);
    }

    public static GoalSpecification specification(String description) {
        return new GoalSpecification("Legacy goal", description == null || description.isBlank()
                ? "Imported legacy goal" : description, Set.of(), List.of());
    }

    /** An extra subgoal (an augmentation, T2-EI) is optional for its parent's closure; any other is required. */
    public static GoalRelationshipType relationshipType(GoalEntity entry) {
        return entry.getMetadata() != null && GoalPlannerService.SUBGOAL_ORIGIN_EXTRA.equals(
                entry.getMetadata().get(GoalPlannerService.SUBGOAL_ORIGIN_KEY))
                ? GoalRelationshipType.OPTIONAL_SUBGOAL : GoalRelationshipType.REQUIRED_SUBGOAL;
    }

    /**
     * The planner's status for a committed one. The planner has no status for a goal that is created but not yet
     * active, or suspended; no production transition produces either, so meeting one is an error, not ACTIVE.
     */
    public static GoalStatus plannerStatus(com.walpro.autobuilder.kernel.domain.goal.GoalStatus status) {
        return switch (status) {
            case ACTIVE -> GoalStatus.ACTIVE;
            case CREATED, SUSPENDED -> throw new IllegalStateException("The planner has no status for a " + status + " goal");
            case FULFILLED -> GoalStatus.COMPLETED;
            case FAILED -> GoalStatus.GIVEN_UP;
            case SUBSUMED, CANCELLED -> GoalStatus.SUBSUMED;
        };
    }

    public static GoalDispositionRecorded.Kind kind(GoalDisposition disposition) {
        return switch (disposition) {
            case DELEGATED -> GoalDispositionRecorded.Kind.DELEGATED;
            case GRADUATED -> GoalDispositionRecorded.Kind.GRADUATED;
            case SUBSUMED -> GoalDispositionRecorded.Kind.SUBSUMED;
            case ABANDONED -> GoalDispositionRecorded.Kind.ABANDONED;
            case REOPENED -> GoalDispositionRecorded.Kind.REOPENED;
            case REGROUNDED -> GoalDispositionRecorded.Kind.REGROUNDED;
        };
    }

    /**
     * Puts a committed goal's status, the time it was decided and its rationale onto the planner's goal, as the
     * journal has them. A goal that reopens loses its criteria bank: reopened work earns its closure again.
     *
     * @return whether the planner's goal changed
     */
    public static boolean applyCommittedStatus(GoalEntity goal, GoalLifecycleCommands.CommittedGoal published) {
        var status = published.status();
        if (published.decidedAt() == null && goal.getStatus() == status) return false;
        var terminalAt = published.decidedAt() != null ? published.decidedAt() : java.time.Instant.now();
        var completed = status == GoalStatus.COMPLETED ? terminalAt : null;
        var givenUp = status == GoalStatus.SUBSUMED || status == GoalStatus.GIVEN_UP ? terminalAt : null;
        var rationale = status == GoalStatus.ACTIVE ? null
                : published.decidedAt() != null ? published.rationale() : goal.getResolution();
        if (goal.getStatus() == status && java.util.Objects.equals(goal.getCompleted(), completed)
                && java.util.Objects.equals(goal.getGivenUp(), givenUp) && java.util.Objects.equals(goal.getResolution(), rationale)) return false;
        if (goal.getStatus() != status && status == GoalStatus.ACTIVE && goal.getMetadata() != null) {
            goal.getMetadata().remove("criteriaPassStatus");
        }
        goal.setStatus(status);
        goal.setCompleted(completed);
        goal.setGivenUp(givenUp);
        goal.setResolution(rationale);
        return true;
    }

}
