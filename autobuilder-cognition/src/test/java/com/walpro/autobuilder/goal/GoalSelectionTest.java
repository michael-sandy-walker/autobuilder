package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-MD step 4: the pointer's moves, each over the order the tree reads now. */
class GoalSelectionTest {

    private final Map<String, GoalEntity> tree = new LinkedHashMap<>();
    private final GoalSelection current = new GoalSelection();

    private GoalEntity add(String id, String parent, GoalStatus status, int created) {
        GoalEntity g = new GoalEntity(id, id, "planner", parent == null ? GoalType.GOAL : GoalType.SUBGOAL, parent);
        g.setStatus(status);
        g.setCreated(Instant.ofEpochSecond(created));
        tree.put(id, g);
        return g;
    }

    private NextGoalSelection order() {
        return new NextGoalSelection(tree, "root", current.id(), 0, 0);
    }

    @Test
    void movingOnFromAFinishedGoalTakesWhatFollowsItElseTheFirstActiveLeaf() {
        add("root", null, GoalStatus.ACTIVE, 0);
        add("a", "root", GoalStatus.COMPLETED, 1);
        add("b", "root", GoalStatus.ACTIVE, 2);
        current.point("a");

        assertThat(current.moveOnFrom("a", order())).isEqualTo("b");
        assertThat(current.id()).isEqualTo("b");

        tree.get("b").setStatus(GoalStatus.COMPLETED);
        assertThat(current.moveOnFrom("b", order())).as("nothing left").isNull();
    }

    @Test
    void aStalePointerIsRepairedWithItsReason() {
        add("root", null, GoalStatus.ACTIVE, 0);
        add("a", "root", GoalStatus.GIVEN_UP, 1);
        add("b", "root", GoalStatus.ACTIVE, 2);
        current.point("a");

        GoalSelection.Move move = current.repairIfStale(order());

        assertThat(move).isEqualTo(new GoalSelection.Move("a", "b", "given_up"));
        assertThat(current.repairIfStale(order())).as("healthy now").isNull();
    }

    @Test
    void withNothingCurrentRemainingWorkBecomesCurrentOnlyThen() {
        add("root", null, GoalStatus.ACTIVE, 0);
        GoalEntity b = add("b", "root", GoalStatus.ACTIVE, 2);

        assertThat(current.recoverWhenNone(List.of(b), order())).isEqualTo("b");
        assertThat(current.recoverWhenNone(List.of(b), order())).as("something is current").isNull();
        current.point(null);
        assertThat(current.recoverWhenNone(List.of(), order())).as("nothing left: the caller decides").isNull();
    }
}
