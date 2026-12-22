package com.walpro.autobuilder.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A checkpoint stores the carried cycle context as JSON ({@code checkpoints/<cycle>/context.json}) and a rewind or a
 * Continue reads it back. The goal lists are typed by the {@link GoalView} interface, which JSON cannot construct; a
 * context whose lists were not empty came back unreadable, and the restore was refused as "carried cycle context is
 * MISSING" (checkpoint-restore driver, 2026-12-22).
 */
class CycleContextDataRoundTripTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    @DisplayName("a carried context with goals in its lists reads back as it was written")
    void goalListsRoundTrip() throws Exception {
        GoalEntity open = new GoalEntity("sub-1", "Add GET /loans", "evolution", GoalType.SUBGOAL, "root");
        GoalEntity done = new GoalEntity("sub-2", "Add POST /books", "evolution", GoalType.SUBGOAL, "root");
        done.setStatus(GoalStatus.COMPLETED);
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-7")
                .remainingGoals(List.of(open))
                .completedGoals(List.of(done))
                .abandonedGoals(List.of())
                .build();

        CycleContextData read = mapper.readValue(mapper.writeValueAsString(context), CycleContextData.class);

        assertThat(read.remainingGoals()).extracting(GoalView::getId, GoalView::getDescription)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("sub-1", "Add GET /loans"));
        assertThat(read.completedGoals()).extracting(GoalView::getId, GoalView::getStatus)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("sub-2", GoalStatus.COMPLETED));
        assertThat(read.abandonedGoals()).isEmpty();
    }
}
