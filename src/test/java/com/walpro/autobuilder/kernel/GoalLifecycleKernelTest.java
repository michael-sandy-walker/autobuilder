package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.ClaimRefutation;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.AdvancePointer;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.ApplyCompletion;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.CheckRoot;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.ClaimChecked;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.ClearNoOp;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.CheckRootAfterPromotion;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.CompleteGoal;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.CompletionApplied;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.FinishPromotion;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Finished;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Goal;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.MarkPlanned;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Plan;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.PlanningFinished;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.RefutationRepair;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.RequestReplan;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.RootChecked;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.VerifyClaim;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.WriteBank;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.walpro.autobuilder.kernel.GoalLifecycleKernel.step;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class GoalLifecycleKernelTest {
    @Test
    void completesAndPromotesThroughOneInMemoryEntryPoint() {
        var world = new World("root", "first",
                List.of(root(GoalStatus.ACTIVE), goal("parent", "root"), goal("first", "parent"),
                        goal("second", "parent")), Set.of());

        var pending = step(State.ready(world), new CompleteGoal("first", "checked", true, true));

        assertThat(pending.state().phase()).isInstanceOf(VerifyClaim.class);
        assertThat(pending.state().world().node("first").bank()).containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 2, true));
        assertThat(pending.effects()).containsExactly(
                new WriteBank("first", new GoalCriteriaPolicy.ReplaceBank(Map.of(1, true, 2, true)), false));
        assertThat(world.node("first").bank()).containsEntry(2, false);

        var verified = step(pending.state(), new ClaimChecked("first", Optional.empty(), pending.state().world()));
        assertThat(verified.state().world().goal("first").status()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(verified.state().world().activeGoalId()).isEqualTo("first");
        assertThat(verified.effects()).singleElement().isInstanceOf(ApplyCompletion.class);

        var advanced = step(verified.state(), new CompletionApplied(verified.state().world()));
        assertThat(advanced.state().phase()).isInstanceOf(CheckRootAfterPromotion.class);
        assertThat(advanced.state().world().activeGoalId()).isEqualTo("second");
        assertThat(advanced.state().world().node("second").bank()).containsEntry(2, false);
        assertThat(advanced.effects()).containsExactly(new AdvancePointer("second"), new ClearNoOp());

        var finished = step(advanced.state(), new RootChecked(advanced.state().world()));
        assertThat(finished.state().phase()).isEqualTo(new Finished(true));
        assertThat(finished.state().world().activeGoalId()).isEqualTo("second");
        assertThat(finished.effects()).containsExactly(new FinishPromotion("first"));
    }

    @Test
    void refutationKeepsCurrentWorkAndInvalidatesOnlyTheAttributedEvidence() {
        var starting = State.ready(new World("root", "leaf", List.of(root(GoalStatus.ACTIVE),
                goal("leaf", "root")), Set.of()));
        var pending = step(starting, new CompleteGoal("leaf", null, true, false));
        var evidence = new ClaimRefutation("contradicted", List.of("second criterion"));

        assertThatIllegalStateException().isThrownBy(() ->
                step(pending.state(), new ClaimChecked("another-goal", Optional.of(evidence), pending.state().world())));
        var refused = step(pending.state(), new ClaimChecked("leaf", Optional.of(evidence), pending.state().world()));
        assertThat(refused.state().phase()).isEqualTo(new Finished(false));
        assertThat(refused.state().world().goal("leaf").status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(refused.state().world().activeGoalId()).isEqualTo("leaf");
        assertThat(refused.state().world().node("leaf").bank()).containsExactlyEntriesOf(Map.of(1, true));
        assertThat(refused.effects()).hasSize(3);
        assertThat(refused.effects().getFirst()).isInstanceOf(ApplyCompletion.class);
        assertThat(refused.effects().subList(1, 3)).containsExactly(
                new WriteBank("leaf", new GoalCriteriaPolicy.ReplaceBank(Map.of(1, true)), true),
                new RefutationRepair("leaf", evidence));
    }

    @Test
    void refutationUsesFreshBankEvidenceObservedDuringVerification() {
        var world = new World("root", "leaf", List.of(root(GoalStatus.ACTIVE), goal("leaf", "root")), Set.of());
        var pending = step(State.ready(world), new CompleteGoal("leaf", null, true, false));
        var refreshed = world.withBank("leaf", Map.of(1, false, 2, true));
        var evidence = new ClaimRefutation("contradicted", List.of("second criterion"));

        var refused = step(pending.state(), new ClaimChecked("leaf", Optional.of(evidence), refreshed));
        assertThat(refused.state().world().node("leaf").bank()).containsExactlyEntriesOf(Map.of(1, false));
    }

    @Test
    void completionKeepsAChangedWorldObservedAfterTheFinalRootCheck() {
        var world = new World("root", "first",
                List.of(root(GoalStatus.ACTIVE), goal("parent", "root"), goal("first", "parent"),
                        goal("second", "parent")), Set.of());
        var pending = step(State.ready(world), new CompleteGoal("first", null, true, false));
        var verified = step(pending.state(), new ClaimChecked("first", Optional.empty(), world));
        var advanced = step(verified.state(), new CompletionApplied(verified.state().world()));
        var observed = new World("root", "reopened", List.of(root(GoalStatus.ACTIVE),
                advanced.state().world().node("first"), goal("second", "parent"), goal("reopened", "root")), Set.of());

        var finished = step(advanced.state(), new RootChecked(observed));
        assertThat(finished.state().world()).isEqualTo(observed);
        assertThat(finished.effects()).containsExactly(new FinishPromotion("first"));
    }

    @Test
    void activeChildrenBlockVerificationEvenWhenEveryLeafIsHeld() {
        var world = new World("root", "parent",
                List.of(root(GoalStatus.ACTIVE), goal("parent", "root"), goal("child", "parent")),
                Set.of("child"));

        var result = step(State.ready(world), new CompleteGoal("parent", null, true, false));
        assertThat(result.state().phase()).isEqualTo(new Finished(true));
        assertThat(result.state().world().goal("parent").status()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(result.state().world().activeGoalId()).isEqualTo("parent");
        assertThat(result.effects()).hasSize(2).last().isEqualTo(new ClearNoOp());
    }

    @Test
    void rootEvidenceCanSkipPlanningAndFreshPlannerEvidenceCanSelectNewWork() {
        var world = new World("root", "leaf", List.of(root(GoalStatus.ACTIVE), goal("leaf", "root")), Set.of());
        var pending = step(State.ready(world), new CompleteGoal("leaf", null, true, false));
        var verified = step(pending.state(), new ClaimChecked("leaf", Optional.empty(), pending.state().world()));
        var completed = verified.state().world();
        var beforePlan = step(verified.state(), new CompletionApplied(completed));
        assertThat(beforePlan.state().phase()).isInstanceOf(CheckRoot.class);

        var closed = new World("root", "leaf",
                List.of(root(GoalStatus.COMPLETED), completed.node("leaf")), Set.of());
        var noPlan = step(beforePlan.state(), new RootChecked(closed));
        assertThat(noPlan.state().phase()).isInstanceOf(CheckRootAfterPromotion.class);
        assertThat(noPlan.state().world().activeGoalId()).isNull();

        var planning = step(beforePlan.state(), new RootChecked(completed));
        assertThat(planning.state().phase()).isInstanceOf(Plan.class);
        var planned = new World("root", "leaf",
                List.of(root(GoalStatus.ACTIVE), completed.node("leaf"), goal("generated", "root")), Set.of());
        var advanced = step(planning.state(), new PlanningFinished(planned, 1));
        assertThat(advanced.state().world().activeGoalId()).isEqualTo("generated");
        assertThat(advanced.state().world().goal("root").plannedOnce()).isTrue();

        var deduped = step(planning.state(), new PlanningFinished(completed, 0));
        assertThat(deduped.effects()).containsExactly(
                new MarkPlanned("root"), new AdvancePointer(null), new ClearNoOp(), new RequestReplan(), new FinishPromotion("leaf"));
    }

    private static Goal root(GoalStatus status) {
        return new Goal(new GoalPromotionPolicy.Goal("root", null, status, false), false, List.of(), null);
    }

    private static Goal goal(String id, String parent) {
        return new Goal(new GoalPromotionPolicy.Goal(id, parent, GoalStatus.ACTIVE, false), true,
                List.of("first criterion", "second criterion"), Map.of(1, true, 2, false));
    }
}
