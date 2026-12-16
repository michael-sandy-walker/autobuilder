package com.walpro.autobuilder.run.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T4-MD: a goal's definition is typed fields; its metadata is working state. A goal stored before 2026-12-16 (GoalStack,
 * the graph, an imported tree) kept its definition in metadata and is taken into the fields when loaded.
 */
class LegacyGoalDefinitionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private static Map<String, Object> storedBefore() {
        var m = new HashMap<String, Object>();
        m.put("acceptanceCriteria", List.of("a loan is recorded", "a returned loan is closed"));
        m.put("subgoalOrigin", "extra");
        m.put("inputId", "input-2");
        m.put("sourceGoalId", "goal-from-other-project");
        m.put("earnedBy", "reverse-engineering");
        m.put("planRationale", "loans after books and members");
        m.put("undefinedSymbols", "LoanService,LoanRepository");
        m.put("criteriaBinding", Map.of("1", "SPEC", "2", "AUTHORED"));
        m.put("originatingGate", "boot-gate");
        m.put("bootClaim", "criterion");
        m.put("bootClaimCriteria", List.of("GET /loans returns 200"));
        m.put("blockerType", "BUILD_FIX");
        m.put("intentCheckItem", "true");
        m.put("subsumptionReason", "COVERED");
        m.put("letGoWithObjectiveMet", Boolean.TRUE);
        m.put("mergeCount", 2);
        return m;
    }

    @Test
    void aDefinitionStoredInMetadataIsTakenIntoTheTypedFieldsAndWrittenBackTheSameWay() {
        var goal = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, null, "root",
                storedBefore());

        assertThat(goal.getAcceptanceCriteria()).containsExactly("a loan is recorded", "a returned loan is closed");
        assertThat(goal.getOrigin()).isEqualTo(SubgoalOrigin.EXTRA);
        assertThat(goal.getPlanning()).isEqualTo(new GoalPlanning("input-2", "goal-from-other-project",
                "reverse-engineering", "loans after books and members", List.of("LoanService", "LoanRepository"),
                Map.of("1", "SPEC", "2", "AUTHORED"),
                new GoalPlanning.WorkItem("boot-gate", "criterion", List.of("GET /loans returns 200"), "BUILD_FIX", true),
                "COVERED", true));
        assertThat(goal.getMetadata()).containsOnlyKeys("mergeCount");
        assertThat(LegacyGoalDefinition.withDefinition(goal)).isEqualTo(storedBefore());
    }

    @Test
    void theWorkingStateRefusesADefinitionKeyReadOrWritten() {
        var goal = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, "root");

        assertThatThrownBy(() -> goal.getMetadata().put("acceptanceCriteria", List.of("x")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("acceptanceCriteria");
        assertThatThrownBy(() -> goal.getMetadata().get("originatingGate"))
                .isInstanceOf(IllegalArgumentException.class);
        goal.getMetadata().put("mergeCount", 1);
        assertThat(goal.getMergeCount()).isEqualTo(1);
    }

    @Test
    void aGoalStackWrittenNowAndOneWrittenBeforeLoadAlike() throws Exception {
        var before = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, null, "root",
                storedBefore());
        String oldForm = MAPPER.writeValueAsString(Map.of("id", "loans", "description", "Lend books",
                "metadata", storedBefore()));
        String newForm = MAPPER.writeValueAsString(before);

        var fromOld = MAPPER.readValue(oldForm, GoalEntity.class);
        var fromNew = MAPPER.readValue(newForm, GoalEntity.class);

        assertThat(fromNew.getAcceptanceCriteria()).isEqualTo(fromOld.getAcceptanceCriteria());
        assertThat(fromNew.getOrigin()).isEqualTo(fromOld.getOrigin()).isEqualTo(SubgoalOrigin.EXTRA);
        assertThat(fromNew.getPlanning()).isEqualTo(fromOld.getPlanning()).isEqualTo(before.getPlanning());
        assertThat(MAPPER.readTree(newForm).path("metadata").has("acceptanceCriteria")).isFalse();
    }

    @Test
    void aTreeReadAsJsonIsPutInTheFormItsReadersExpect() throws Exception {
        var goal = new GoalEntity("loans", "Lend books", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, null, "root",
                storedBefore());
        var tree = MAPPER.readTree(MAPPER.writeValueAsString(Map.of("goalTree", goal)));

        LegacyGoalDefinition.asLegacyTree(tree);

        var metadata = MAPPER.convertValue(tree.path("goalTree").path("metadata"), Map.class);
        assertThat(metadata).isEqualTo(MAPPER.convertValue(storedBefore(), Map.class));
        assertThat(tree.path("goalTree").has("planning")).isFalse();
    }
}
