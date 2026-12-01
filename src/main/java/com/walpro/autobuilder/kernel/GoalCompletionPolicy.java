package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.ClaimRefutation;
import com.walpro.autobuilder.goal.GoalStatus;

import java.util.Objects;
import java.util.Optional;

/** Plans final goal completion from a snapshot and claim evidence. */
public final class GoalCompletionPolicy {
    private GoalCompletionPolicy() {}

    public record State(GoalStatus status, String activeGoalId) {}

    public record Request(String goalId, String resolution) {}

    public record Snapshot(Request request, State state, long activeChildCount, String eligibleLeafId) {}

    public sealed interface Preparation permits VerificationRequired, Transition {}

    public record VerificationRequired(Request request, State state) implements Preparation {}

    public sealed interface Reason permits ActiveChildren, Refuted, Complete {}

    public record ActiveChildren(long count, String eligibleLeafId) implements Reason {}

    public record Refuted(ClaimRefutation evidence) implements Reason {}

    public record Complete(String resolution) implements Reason {}

    public record Transition(String goalId, State before, State after, Reason reason) implements Preparation {
        public Optional<Complete> completionWrite() {
            return reason instanceof Complete complete ? Optional.of(complete) : Optional.empty();
        }

        public Optional<String> activeGoalWrite() {
            return Objects.equals(before.activeGoalId(), after.activeGoalId())
                    ? Optional.empty()
                    : Optional.ofNullable(after.activeGoalId());
        }
    }

    /** A kept import can arrive with a completion observation from its producing run. */
    public static Optional<Complete> importedCompletion(boolean metAtImport) {
        return metAtImport ? Optional.of(new Complete("already met when its import was kept")) : Optional.empty();
    }

    public static Preparation prepare(Snapshot snapshot) {
        State before = snapshot.state();
        if (snapshot.activeChildCount() == 0) {
            return new VerificationRequired(snapshot.request(), before);
        }
        State after = snapshot.eligibleLeafId() == null
                ? before
                : new State(before.status(), snapshot.eligibleLeafId());
        return new Transition(snapshot.request().goalId(), before, after,
                new ActiveChildren(snapshot.activeChildCount(), snapshot.eligibleLeafId()));
    }

    public static Transition resolve(VerificationRequired verification, Optional<ClaimRefutation> evidence) {
        Request request = verification.request();
        State before = verification.state();
        if (evidence.isPresent()) {
            return new Transition(request.goalId(), before, before,
                    new Refuted(evidence.orElseThrow()));
        }
        // The verifier can refute a claim. Its silence does not establish that it was checked.
        State after = new State(GoalStatus.COMPLETED, before.activeGoalId());
        // Re-completion still writes the timestamp and requested resolution through the existing applier.
        return new Transition(request.goalId(), before, after, new Complete(request.resolution()));
    }
}
