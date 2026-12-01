package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Goal;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.walpro.autobuilder.kernel.GoalLifecycleKernel.step;
import static org.assertj.core.api.Assertions.assertThat;

class GoalRecoveryLifecycleTest {
    @Test
    void exhaustionRetiresOrdinaryWorkAdoptsMergeBearingWorkAndSelectsANewGoal() {
        var world = new World("root", "exhausted", List.of(
                goal("root", null, 0), goal("parent", "root", 0), goal("exhausted", "parent", 0),
                goal("protected", "exhausted", 2), goal("ordinary", "exhausted", 0),
                goal("following", "parent", 0)), Set.of());

        var decision = step(startVerification(world, 0, 3), new GoalExhaustionFlow.Verified(Map.of(), List.of()));
        var division = step(decision.state(), new GoalExhaustionFlow.RetryRead(true, 0, 0));
        var exhausted = step(division.state(), new GoalExhaustionFlow.DivisionRead(true));
        var giveUp = (GoalExhaustionFlow.GiveUp) exhausted.effects().getFirst();
        assertThat(giveUp.resolution()).isEqualTo("exhausted after 1 cycles without merge");

        var retirement = step(State.ready(exhausted.state().world()), new GoalRetirementFlow.Retire(
                giveUp.goalId(), giveUp.resolution(), GoalRetirementFlow.Advance.IF_CURRENT));
        assertThat(retirement.effects()).containsExactly(
                new GoalRetirementFlow.WriteGivenUp("exhausted", giveUp.resolution(), null),
                new GoalRetirementFlow.SaveRetired("exhausted", GoalStatus.GIVEN_UP, true));
        var adopt = step(retirement.state(), new GoalRetirementFlow.Written(retirement.state().world()));
        assertThat(adopt.state().phase()).isInstanceOf(GoalRetirementFlow.ReviewAdoption.class);

        var adopted = step(adopt.state(), new GoalRetirementFlow.AdoptionReviewed(
                adopt.state().world(), "protected", null));
        assertThat(adopted.state().world().goal("protected").parentId()).isEqualTo("parent");
        assertThat(adopted.effects()).containsExactly(new GoalRetirementFlow.AdoptChild(
                "protected", "exhausted", "parent", giveUp.resolution(), false));

        var ordinary = step(adopted.state(), new GoalRetirementFlow.Written(adopted.state().world()));
        assertThat(ordinary.effects().getFirst()).isEqualTo(new GoalRetirementFlow.WriteGivenUp(
                "ordinary", "cascade from parent: " + giveUp.resolution(), "exhausted"));
        var next = step(ordinary.state(), new GoalRetirementFlow.Written(ordinary.state().world()));
        assertThat(next.effects()).containsExactly(new GoalRetirementFlow.SelectNext("exhausted", "protected"));

        var recovered = step(exhausted.state(), new GoalExhaustionFlow.RecoveryApplied(next.state().world()));
        assertThat(recovered.effects()).containsExactly(new GoalExhaustionFlow.Recover());
        assertThat(recovered.state().world().activeGoalId()).isEqualTo("protected");
        assertThat(recovered.state().world().goal("ordinary").status()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(recovered.state().world().goal("protected").status()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void declinedRescopeFallsThroughToAnEarnedRetryBeforeDivision() {
        var world = simpleWorld();
        var partial = step(startVerification(world, 0, 3),
                new GoalExhaustionFlow.Verified(Map.of(1, true, 2, false), List.of("one", "two")));
        assertThat(partial.effects()).containsExactly(
                new GoalExhaustionFlow.Bank("exhausted", Map.of(1, true, 2, false), false));
        var rescope = (GoalExhaustionFlow.Replace) partial.state().phase();
        assertThat(rescope.kind()).isEqualTo(GoalExhaustionFlow.Replacement.RESCOPE);
        assertThat(rescope.unmetCriteria()).containsExactly("two");

        var declined = step(partial.state(), new GoalExhaustionFlow.ReplacementApplied(
                partial.state().world(), List.of()));
        var retry = step(declined.state(), new GoalExhaustionFlow.RetryRead(false, 0, 1));
        assertThat(retry.effects()).containsExactly(new GoalExhaustionFlow.RecordRetry("exhausted", 1, 1, true));
        assertThat(retry.state().phase()).isInstanceOf(GoalLifecycleKernel.Finished.class);

        var replaced = step(partial.state(), new GoalExhaustionFlow.ReplacementApplied(
                world.withPointer("residue"), List.of("residue")));
        assertThat(replaced.effects()).containsExactly(new GoalExhaustionFlow.Replaced(
                "exhausted", GoalExhaustionFlow.Replacement.RESCOPE, List.of("residue"), 1));
        assertThat(replaced.state().world().activeGoalId()).isEqualTo("residue");
    }

    @Test
    void deniedRetryIsRecordedAndDeclinedDivisionFallsThroughToRetirement() {
        var world = simpleWorld();
        var verification = step(startVerification(world, 1, 3),
                new GoalExhaustionFlow.Verified(Map.of(1, false, 2, false), List.of("one", "two")));
        var denied = step(verification.state(), new GoalExhaustionFlow.RetryRead(false, 2, 2));
        assertThat(denied.effects()).containsExactly(new GoalExhaustionFlow.RecordRetry("exhausted", 3, 2, false));
        var divide = step(denied.state(), new GoalExhaustionFlow.DivisionRead(false));
        assertThat(divide.state().phase()).isInstanceOf(GoalExhaustionFlow.Replace.class);

        var retired = step(divide.state(), new GoalExhaustionFlow.ReplacementApplied(world, List.of()));
        assertThat(retired.effects()).containsExactly(new GoalExhaustionFlow.GiveUp(
                "exhausted", 2, 3, "exhausted after 2 cycles without merge"));
    }

    @Test
    void theIncrementedCountTriggersRunawayOnlyAfterRetirementIsApplied() {
        var world = simpleWorld();
        var verification = step(startVerification(world, 2, 3), new GoalExhaustionFlow.Verified(Map.of(), List.of()));
        var retired = step(verification.state(), new GoalExhaustionFlow.RetryRead(true, 0, 0));
        assertThat(retired.effects()).containsExactly(new GoalExhaustionFlow.GiveUp(
                "exhausted", 3, 3, "exhausted after 3 cycles without merge"));
        var applied = step(retired.state(), new GoalExhaustionFlow.RecoveryApplied(world.withPointer(null)));
        assertThat(applied.effects()).containsExactly(new GoalExhaustionFlow.Runaway(3));
    }

    private static State startVerification(World world, int exhausted, int limit) {
        var begun = step(State.ready(world), new GoalExhaustionFlow.Exhaust(
                "exhausted", false, 0, 2, exhausted, limit));
        return step(begun.state(), new GoalExhaustionFlow.BankRead(false)).state();
    }

    private static World simpleWorld() {
        return new World("root", "exhausted", List.of(goal("root", null, 0), goal("exhausted", "root", 0)), Set.of());
    }

    private static Goal goal(String id, String parent, int merges) {
        return new Goal(new GoalPromotionPolicy.Goal(id, parent, GoalStatus.ACTIVE, false), parent != null,
                List.of("one", "two"), null, merges, 0);
    }
}
