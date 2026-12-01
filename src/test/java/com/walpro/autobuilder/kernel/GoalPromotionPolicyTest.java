package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalCriteriaPolicy.ClearBank;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.Goal;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.NextWork;
import com.walpro.autobuilder.kernel.GoalCriteriaPolicy.ReplaceBank;
import com.walpro.autobuilder.kernel.GoalPromotionPolicy.Tree;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GoalPromotionPolicyTest {
    private static final Goal ROOT = new Goal("root", null, GoalStatus.ACTIVE, false);

    @Test
    void picksTheNextAdmittedLeafInTheBranch() {
        var tree = new TestTree(List.of(ROOT,
                new Goal("parent", "root", GoalStatus.ACTIVE, false),
                new Goal("completed", "parent", GoalStatus.COMPLETED, false),
                new Goal("held", "parent", GoalStatus.ACTIVE, false),
                new Goal("branch", "parent", GoalStatus.ACTIVE, false),
                new Goal("leaf", "branch", GoalStatus.ACTIVE, false)), Set.of("held"));

        assertThat(GoalPromotionPolicy.afterCompletion(tree, "completed"))
                .isEqualTo(new NextWork("leaf", null));
    }

    @Test
    void anActiveParentWithFinishedChildrenGetsItsOwnCompletionDecision() {
        var tree = new TestTree(List.of(ROOT,
                new Goal("parent", "root", GoalStatus.ACTIVE, false),
                new Goal("completed", "parent", GoalStatus.COMPLETED, false)), Set.of());

        assertThat(GoalPromotionPolicy.afterCompletion(tree, "completed"))
                .isEqualTo(new NextWork("parent", null));
    }

    @Test
    void requestsPlanningOnceAndSelectsWorkFromTheUpdatedTree() {
        Goal completed = new Goal("completed", "root", GoalStatus.COMPLETED, false);
        var before = new TestTree(List.of(ROOT, completed), Set.of());
        var work = GoalPromotionPolicy.afterCompletion(before, "completed");
        assertThat(work).isEqualTo(new NextWork(null, "root"));

        var after = new TestTree(List.of(new Goal("root", null, GoalStatus.ACTIVE, true), completed,
                new Goal("generated", "root", GoalStatus.ACTIVE, false)), Set.of());
        assertThat(GoalPromotionPolicy.selectNext(after, work, "root")).isEqualTo("generated");

        var exhausted = new TestTree(List.of(new Goal("root", null, GoalStatus.ACTIVE, true), completed), Set.of());
        assertThat(GoalPromotionPolicy.afterCompletion(exhausted, "completed")).isEqualTo(new NextWork(null, null));
        assertThat(GoalPromotionPolicy.selectNext(exhausted, new NextWork(null, null), null)).isNull();
    }

    @Test
    void fallsBackToTheRootTraversalWhenBranchLeavesAreHeld() {
        var tree = new TestTree(List.of(ROOT,
                new Goal("parent", "root", GoalStatus.ACTIVE, false),
                new Goal("completed", "parent", GoalStatus.COMPLETED, false),
                new Goal("held", "parent", GoalStatus.ACTIVE, false),
                new Goal("other", "root", GoalStatus.ACTIVE, false)), Set.of("held"));
        var work = GoalPromotionPolicy.afterCompletion(tree, "completed");

        assertThat(work).isEqualTo(new NextWork(null, null));
        // A branch with active but held work is still eligible as a parent in the legacy traversal.
        assertThat(GoalPromotionPolicy.selectNext(tree, work, null)).isEqualTo("parent");
    }

    @Test
    void verificationInvalidatesTheAttributedBankEntriesOrClearsAnUnattributableBank() {
        var criteria = List.of("first", "second");
        var bank = GoalCriteriaPolicy.fulfilledCriteria(criteria.size());
        assertThat(bank).containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 2, true));
        assertThat(GoalCriteriaPolicy.afterRefutation(criteria, bank, List.of("second")))
                .isEqualTo(new ReplaceBank(Map.of(1, true)));
        assertThat(GoalCriteriaPolicy.afterRefutation(criteria, bank, List.of("unknown")))
                .isEqualTo(new ClearBank());
        assertThat(GoalCriteriaPolicy.afterRefutation(criteria, bank, List.of()))
                .isEqualTo(new ClearBank());
    }

    @Test
    void admissionKeepsCurrentWorkAndAnExplicitSelectionCanPinHeldWork() {
        var leaves = List.of("oldest", "middle", "current");
        assertThat(GoalPromotionPolicy.heldLeaves(leaves, "current", 2)).containsExactly("middle");
        assertThat(GoalPromotionPolicy.heldLeaves(leaves, "current", 0)).isEmpty();
        assertThat(GoalPromotionPolicy.activation("middle", true, true, GoalStatus.ACTIVE, "current"))
                .isEqualTo(GoalPromotionPolicy.Activation.SELECT);
        assertThat(GoalPromotionPolicy.activation("current", true, true, GoalStatus.ACTIVE, "current"))
                .isEqualTo(GoalPromotionPolicy.Activation.ALREADY_CURRENT);
    }

    @Test
    void manualCriterionRemovalResetsEvidenceAndAnEditOnlyChangesText() {
        var criteria = List.of("first", "second");
        var removal = GoalCriteriaPolicy.removeCriterion(criteria, 1);
        assertThat(removal.criteria()).containsExactly("second");
        assertThat(removal.evidence().bank()).isEmpty();
        assertThat(removal.evidence().failStreak()).isEmpty();
        assertThat(GoalCriteriaPolicy.replaceCriterion(criteria, 1, " changed ")).containsExactly("changed", "second");
        assertThat(criteria).containsExactly("first", "second");
    }

    @Test
    void restoreDistinguishesExplicitExhaustionFromMissingLegacyState() {
        var tree = new TestTree(List.of(ROOT,
                new Goal("active", "root", GoalStatus.ACTIVE, false),
                new Goal("done", "root", GoalStatus.COMPLETED, false)), Set.of());

        assertThat(GoalPromotionPolicy.restorePointer(tree, null, true)).isNull();
        assertThat(GoalPromotionPolicy.restorePointer(tree, null, false)).isEqualTo("active");
        assertThat(GoalPromotionPolicy.restorePointer(tree, "active", true)).isEqualTo("active");
        assertThat(GoalPromotionPolicy.restorePointer(tree, "done", true)).isEqualTo("active");
    }

    private record TestTree(List<Goal> goals, Set<String> heldLeaves) implements Tree {
        @Override public String rootId() { return ROOT.id(); }

        @Override
        public Goal goal(String id) {
            return goals.stream().filter(goal -> goal.id().equals(id)).findFirst().orElse(null);
        }

        @Override
        public List<Goal> children(String id) {
            return goals.stream().filter(goal -> Objects.equals(goal.parentId(), id)).toList();
        }
    }
}
