package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.Goal;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.Tree;
import com.walpro.autobuilder.kernel.GoalRetirementPolicy.Adopt;
import com.walpro.autobuilder.kernel.GoalRetirementPolicy.Child;
import com.walpro.autobuilder.kernel.GoalRetirementPolicy.Retire;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GoalRetirementPolicyTest {
    @Test
    void onlyABankedSubgoalIsSubsumedOnGiveUp() {
        assertThat(GoalRetirementPolicy.statusAfterGiveUp(true, true)).isEqualTo(GoalStatus.SUBSUMED);
        assertThat(GoalRetirementPolicy.statusAfterGiveUp(true, false)).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(GoalRetirementPolicy.statusAfterGiveUp(false, true)).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void cascadeKeepsChildOrderAndAdoptsProtectedWork() {
        var children = List.of(
                new Child("merged", GoalStatus.ACTIVE, 2, 0),
                new Child("unmerged", GoalStatus.ACTIVE, 0, 0),
                new Child("evicted", GoalStatus.ACTIVE, 5, 1),
                new Child("done", GoalStatus.COMPLETED, 3, 0));
        assertThat(GoalRetirementPolicy.cascade(children))
                .containsExactly(new Adopt("merged"), new Retire("unmerged"), new Retire("evicted"));
    }

    @Test
    void reactivationPassesThroughActiveAncestorsAndAdoptionPrefersSemanticEvidence() {
        var tree = new TestTree(Map.of(
                "root", new Goal("root", null, GoalStatus.GIVEN_UP, false),
                "middle", new Goal("middle", "root", GoalStatus.ACTIVE, false),
                "leaf", new Goal("leaf", "middle", GoalStatus.COMPLETED, false)));
        assertThat(GoalRetirementPolicy.reactivationOrder(tree, "leaf")).containsExactly("leaf", "root");
        assertThat(GoalRetirementPolicy.adoptiveParent(tree, "leaf", null)).isEqualTo("middle");
        assertThat(GoalRetirementPolicy.adoptiveParent(tree, "leaf", "elsewhere")).isEqualTo("elsewhere");
        assertThat(GoalRetirementPolicy.adoptiveParent(tree, "leaf", "leaf")).isEqualTo("root");
    }

    private record TestTree(Map<String, Goal> goals) implements Tree {
        @Override public String rootId() { return "root"; }
        @Override public Goal goal(String id) { return goals.get(id); }

        @Override
        public List<Goal> children(String id) {
            return goals.values().stream().filter(goal -> id.equals(goal.parentId())).toList();
        }

        @Override public Set<String> heldLeaves() { return Set.of(); }
    }
}
