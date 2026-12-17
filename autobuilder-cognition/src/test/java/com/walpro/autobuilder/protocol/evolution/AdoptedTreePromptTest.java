package com.walpro.autobuilder.protocol.evolution;

import com.walpro.autobuilder.run.CycleContextData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-FL: two parts of the evolution prompt that misled the model on an adopted copy of a large project -- the structure
 * summary that filled the whole window, and the surface scan that took words present since adoption for the work done.
 */
class AdoptedTreePromptTest {

    private static String outline(String path, String... members) {
        StringBuilder b = new StringBuilder(path).append('\n');
        for (String m : members) b.append("  ").append(m).append('\n');
        return b.toString();
    }

    private static String largeSummary(int files) {
        StringBuilder s = new StringBuilder();
        s.append(outline("src/main/java/a/GoalPlannerService.java", "addSubGoal(String id, String text)", "promote()"));
        for (int i = 0; i < files; i++) {
            s.append(outline("src/main/java/a/Other" + i + ".java", "method" + i + "One()", "method" + i + "Two()",
                    "method" + i + "Three(String a, String b, String c)"));
        }
        return s.toString();
    }

    @Test
    @DisplayName("a summary that fits is left as it is")
    void aSummaryThatFitsIsUnchanged() {
        String small = largeSummary(2);
        assertThat(EvolutionProtocolContract.boundedSummary(small, "anything", 100_000)).isEqualTo(small);
    }

    @Test
    @DisplayName("a summary too large keeps the outline of the named file and lists the others by path")
    void aLargeSummaryKeepsTheNamedFile() {
        String big = largeSummary(200);
        String out = EvolutionProtocolContract.boundedSummary(big, "guard GoalPlannerService.addSubGoal", 3_000);
        assertThat(out).contains("addSubGoal(String id, String text)");
        assertThat(out).contains("src/main/java/a/Other7.java");
        assertThat(out).doesNotContain("method7One()");
        assertThat(com.walpro.autobuilder.client.PromptTokenBudget.estimateTokens(out)).isLessThanOrEqualTo(3_000);
    }

    @Test
    @DisplayName("when even the paths do not fit, the others become a count and the named file stays")
    void evenPathsTooManyBecomeACount() {
        String out = EvolutionProtocolContract.boundedSummary(largeSummary(2_000), "GoalPlannerService", 400);
        assertThat(out).contains("addSubGoal(String id, String text)");
        assertThat(out).contains("2000 further files");
        assertThat(out).doesNotContain("Other7.java");
    }

    private static CycleContextData scanned() {
        return CycleContextData.builder()
                .cycleName("c")
                .currentSubGoalId("s")
                .currentSubGoalCriteria(List.of("addSubGoal refuses a COMPLETED parent"))
                .previousOutput(Map.of("src/main/java/a/GoalPlannerService.java",
                        "class GoalPlannerService { void addSubGoal() {} // COMPLETED }"))
                .build();
    }

    @Test
    @DisplayName("an adopted file nothing has changed is shown as where existing code is, marked, never as the work done")
    void unchangedAdoptedFilesAreMarkedNotTakenForTheWork() {
        CycleContextData c = scanned();
        String block = EvolutionProtocolContract.currentImplementationStatusBlock(c,
                p -> p.equals("src/main/java/a/GoalPlannerService.java"));
        assertThat(block).contains("src/main/java/a/GoalPlannerService.java (adopted, unchanged)")
                .contains("`addSubGoal`").doesNotContain("#NoDiff").doesNotContain("present");
    }

    /** T2-FW: a pointer, never a verdict -- no "present", no #NoDiff, and it says what it is. */
    @Test
    void itPointsToWhereNamesOccurAndSaysItChecksNothing() {
        String block = EvolutionProtocolContract.currentImplementationStatusBlock(scanned());

        assertThat(block).startsWith("--- WHERE THIS WORK'S NAMES ALREADY OCCUR ---")
                .contains("it does not check what that code does")
                .contains("in: src/main/java/a/GoalPlannerService.java")
                .doesNotContain("#NoDiff").doesNotContain("appear");
    }

    /** T2-FW: on a goal raised because a check failed, the failure is the evidence -- no block. */
    @Test
    void absentOnAGoalRaisedByAFailedCheck() {
        com.walpro.autobuilder.run.goal.GoalEntity item = new com.walpro.autobuilder.run.goal.GoalEntity(
                "s", "[BUILD_FIX] Make the application packageable", "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        item.setPlanning(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE.withWorkItem(
                com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.WorkItem.EMPTY
                        .withBlockerType(com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX)));
        CycleContextData c = scanned().withRemainingGoals(List.of(item));

        assertThat(EvolutionProtocolContract.currentImplementationStatusBlock(c)).isNull();
    }

    @Test
    void absentWhenNoNameOccurs() {
        CycleContextData c = scanned().withCurrentSubGoalCriteria(List.of("RefundLedger keeps every refund"));

        assertThat(EvolutionProtocolContract.currentImplementationStatusBlock(c)).isNull();
    }
}
