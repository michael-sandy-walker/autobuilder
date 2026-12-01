package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.goal.SubsumptionReason;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Goal;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.walpro.autobuilder.goal.GoalStatus.ACTIVE;
import static com.walpro.autobuilder.goal.GoalStatus.COMPLETED;
import static com.walpro.autobuilder.goal.GoalStatus.GIVEN_UP;
import static com.walpro.autobuilder.goal.GoalStatus.SUBSUMED;
import static com.walpro.autobuilder.kernel.GoalLifecycleKernel.step;
import static org.assertj.core.api.Assertions.assertThat;

class GoalReplanningLifecycleTest {
    @Test
    void plannerCanSupersedeCurrentWorkAndLaterReopenItWithoutMovingThePointer() {
        var world = new World("root", "old", List.of(
                goal("root", null, ACTIVE),
                goal("old", "root", ACTIVE), goal("held", "root", ACTIVE), goal("next", "root", ACTIVE)),
                Set.of("held"));
        var review = step(State.ready(world),
                new GoalRetirementFlow.ReviewRemoval("old", "old", "evaluated", "evaluated", false));
        assertThat(review.state().phase()).isInstanceOf(GoalRetirementFlow.InspectRemoval.class);
        var removal = step(review.state(), new GoalRetirementFlow.RemovalInspected(false, false));
        assertThat(removal.effects()).containsExactly(new GoalRetirementFlow.RemovalDecision(
                "old", GoalRetirementFlow.RemovalOutcome.SUPERSEDE));

        var written = step(removal.state(), new GoalRetirementFlow.Subsume("old", "replacement", SubsumptionReason.REPLACED));
        assertThat(written.effects()).containsExactly(
                new GoalRetirementFlow.WriteSubsumed("old", "replacement", SubsumptionReason.REPLACED));
        assertThat(written.state().world().activeGoalId()).isEqualTo("old");
        var moved = step(written.state(), new GoalRetirementFlow.SubsumptionWritten(written.state().world()));
        assertThat(moved.effects()).containsExactly(new GoalRetirementFlow.SelectNext("old", "next"));
        assertThat(moved.state().world().goal("old").status()).isEqualTo(SUBSUMED);

        var reopened = step(moved.state(), new GoalRetirementFlow.Reopen("old"));
        assertThat(reopened.state().world().goal("old").status()).isEqualTo(ACTIVE);
        assertThat(reopened.state().world().activeGoalId()).isEqualTo("next");
        assertThat(reopened.state().world().node("old").bank()).containsEntry(1, false);
    }

    @Test
    void evidenceCanProtectOrFulfillWorkBeforeReplanningSupersedesIt() {
        var world = new World("root", "old", List.of(goal("old", "root", ACTIVE)), Set.of());
        var state = State.ready(world);
        var blocked = step(state, new GoalRetirementFlow.ReviewRemoval("old", "old", "new", null, true));
        assertThat(blocked.effects()).containsExactly(new GoalRetirementFlow.RemovalDecision(
                "old", GoalRetirementFlow.RemovalOutcome.UNEVALUATED));
        var gate = step(state, new GoalRetirementFlow.ReviewRemoval("old", "old", null, null, true));
        assertThat(gate.effects()).containsExactly(new GoalRetirementFlow.RemovalDecision(
                "old", GoalRetirementFlow.RemovalOutcome.GATE_OBSERVATION));

        var check = step(state, new GoalRetirementFlow.CheckPrune("old", true));
        assertThat(check.state().phase()).isEqualTo(new GoalRetirementFlow.VerifyPrune("old", List.of("criterion")));
        assertThat(step(check.state(), new GoalRetirementFlow.PruneVerified(Map.of(1, true))).effects())
                .hasOnlyElementsOfType(GoalRetirementFlow.FulfillBeforePrune.class)
                .hasSize(1);
        assertThat(step(check.state(), new GoalRetirementFlow.PruneVerified(Map.of(1, false))).effects()).isEmpty();
        var review = step(state, new GoalRetirementFlow.ReviewRemoval("old", "old", null, null, false));
        assertThat(step(review.state(), new GoalRetirementFlow.RemovalInspected(true, true)).effects())
                .containsExactly(new GoalRetirementFlow.RemovalDecision("old", GoalRetirementFlow.RemovalOutcome.FULFILLED));
        assertThat(step(review.state(), new GoalRetirementFlow.RemovalInspected(false, true)).effects())
                .containsExactly(new GoalRetirementFlow.RemovalDecision("old", GoalRetirementFlow.RemovalOutcome.OPERATOR_INPUT));
    }

    @Test
    void plannerFallbackUsesTheExplicitRemainingOrderAndLeavesAnEmptyBacklogAlone() {
        var world = new World("root", "old", List.of(
                goal("old", "root", SUBSUMED), goal("held", "root", ACTIVE), goal("next", "root", ACTIVE)),
                Set.of("held"));
        var check = step(State.ready(world), new GoalRetirementFlow.CheckPrunedPointer(SUBSUMED));
        assertThat(check.state().phase()).isInstanceOf(GoalRetirementFlow.ReadRemainingWork.class);
        assertThat(step(check.state(), new GoalRetirementFlow.RemainingWork(List.of())).effects()).isEmpty();
        assertThat(step(check.state(), new GoalRetirementFlow.RemainingWork(List.of("held", "next"))).effects())
                .containsExactly(new GoalRetirementFlow.SelectNext("old", "held"));
        assertThat(step(State.ready(world), new GoalRetirementFlow.CheckPrunedPointer(ACTIVE)).effects()).isEmpty();
    }

    @Test
    void observedReopensPreserveTheDistinctionBetweenContradictedAndReplacedEvidence() {
        var world = new World("root", "current", List.of(
                goal("root", null, COMPLETED), goal("done", "root", COMPLETED), goal("gate", "root", GIVEN_UP)), Set.of());
        var state = State.ready(world);
        var contradicted = step(state, new GoalRetirementFlow.ReopenObserved(
                "done", GoalRetirementFlow.ReopenKind.CONTRADICTED, 0, null));
        assertThat(contradicted.state().world().node("done").bank()).containsEntry(1, false);
        assertThat(contradicted.state().world().goal("root").status()).isEqualTo(COMPLETED);
        assertThat(contradicted.state().world().activeGoalId()).isEqualTo("current");
        assertThat(step(state, new GoalRetirementFlow.ReopenObserved(
                "done", GoalRetirementFlow.ReopenKind.CONTRADICTED, 1, null)).effects()).isEmpty();

        var freshObservation = step(state, new GoalRetirementFlow.ReopenObserved(
                "gate", GoalRetirementFlow.ReopenKind.GATE_OBSERVATION, 2, "still fails"));
        assertThat(freshObservation.state().world().node("gate").bank()).isNull();
        assertThat(freshObservation.effects()).containsExactly(new GoalRetirementFlow.ReopenGoal(
                "gate", GoalRetirementFlow.ReopenKind.GATE_OBSERVATION, true, false, true, 3, true, "still fails"));
        var suiteMoved = step(state, new GoalRetirementFlow.ReopenObserved(
                "gate", GoalRetirementFlow.ReopenKind.SUITE_MOVED, 0, null));
        assertThat(suiteMoved.effects()).containsExactly(new GoalRetirementFlow.ReopenGoal(
                "gate", GoalRetirementFlow.ReopenKind.SUITE_MOVED, false, false, false, null, true, null));
        var twin = step(state, new GoalRetirementFlow.ReopenObserved("done", GoalRetirementFlow.ReopenKind.TWIN, 1, null));
        assertThat(twin.effects()).containsExactly(new GoalRetirementFlow.ReopenGoal(
                "done", GoalRetirementFlow.ReopenKind.TWIN, true, false, true, 2, false, null));
        var root = step(state, new GoalRetirementFlow.ReopenObserved(
                "root", GoalRetirementFlow.ReopenKind.ROOT_WORK, 0, null));
        assertThat(root.effects()).containsExactly(new GoalRetirementFlow.ReopenGoal(
                "root", GoalRetirementFlow.ReopenKind.ROOT_WORK, true, false, false, null, false, null));

        var explicit = step(state, new GoalRetirementFlow.Reopen("gate"));
        assertThat(explicit.effects().stream().map(effect -> ((GoalRetirementFlow.ReopenGoal) effect).goalId()))
                .containsExactly("gate", "root");
    }

    private Goal goal(String id, String parent, GoalStatus status) {
        return new Goal(new GoalPromotionPolicy.Goal(id, parent, status, false),
                parent != null, List.of("criterion"), Map.of(1, false));
    }
}
