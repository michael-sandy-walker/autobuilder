package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.ClaimRefutation;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.ActiveChildren;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Complete;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Refuted;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Request;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Snapshot;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.State;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Transition;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.VerificationRequired;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class GoalCompletionPolicyTest {

    private static final Request REQUEST = new Request("parent", "verified against output");
    private static final State ACTIVE = new State(GoalStatus.ACTIVE, "parent");

    @Test
    void activeChildrenBlockCompletionAndRedirectWorkToTheEligibleLeaf() {
        var preparation = GoalCompletionPolicy.prepare(new Snapshot(REQUEST, ACTIVE, 2, "leaf"));

        assertThat(preparation).isEqualTo(new Transition("parent", ACTIVE,
                new State(GoalStatus.ACTIVE, "leaf"), new ActiveChildren(2, "leaf")));
        var transition = (Transition) preparation;
        assertThat(transition.activeGoalWrite()).contains("leaf");
        assertThat(transition.completionWrite()).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "parent")
    void activeChildrenStillBlockCompletionWhenThePointerCannotAdvance(String eligibleLeafId) {
        var preparation = GoalCompletionPolicy.prepare(new Snapshot(REQUEST, ACTIVE, 1, eligibleLeafId));

        assertThat(preparation).isEqualTo(new Transition("parent", ACTIVE, ACTIVE,
                new ActiveChildren(1, eligibleLeafId)));
        assertThat(((Transition) preparation).activeGoalWrite()).isEmpty();
    }

    @Test
    void aGoalWithoutActiveChildrenRequestsEvidenceForThatGoal() {
        assertThat(GoalCompletionPolicy.prepare(new Snapshot(REQUEST, ACTIVE, 0, null)))
                .isEqualTo(new VerificationRequired(REQUEST, ACTIVE));
    }

    @ParameterizedTest
    @EnumSource(value = GoalStatus.class, names = {"ACTIVE", "COMPLETED"})
    void aRefutationPreservesTheStateAndCarriesTheEvidence(GoalStatus status) {
        var before = new State(status, "parent");
        var evidence = new ClaimRefutation("expected 400, observed 201", List.of("reject input"));
        var transition = GoalCompletionPolicy.resolve(new VerificationRequired(REQUEST, before),
                Optional.of(evidence));

        assertThat(transition).isEqualTo(new Transition("parent", before, before, new Refuted(evidence)));
        assertThat(transition.completionWrite()).isEmpty();
        assertThat(transition.activeGoalWrite()).isEmpty();
    }

    @Test
    void completionChangesOnlyTheRequestedGoalStatus() {
        var transition = GoalCompletionPolicy.resolve(new VerificationRequired(REQUEST, ACTIVE), Optional.empty());

        assertThat(transition).isEqualTo(new Transition("parent", ACTIVE,
                new State(GoalStatus.COMPLETED, "parent"), new Complete(REQUEST.resolution())));
        assertThat(transition.completionWrite()).isPresent();
        assertThat(transition.activeGoalWrite()).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "verification passed")
    void repeatedCompletionStillWritesEvenIfStatusDoesNotChange(String resolution) {
        var completed = new State(GoalStatus.COMPLETED, "other");
        var transition = GoalCompletionPolicy.resolve(new VerificationRequired(new Request("parent", resolution), completed), Optional.empty());

        assertThat(transition.after()).isEqualTo(completed);
        assertThat(transition.completionWrite()).contains(new Complete(resolution));
        assertThat(transition.activeGoalWrite()).isEmpty();
    }
}
