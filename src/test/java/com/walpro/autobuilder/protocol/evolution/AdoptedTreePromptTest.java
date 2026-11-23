package com.walpro.autobuilder.protocol.evolution;

import com.walpro.autobuilder.core.lifecycle.CycleContextData;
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
        assertThat(com.walpro.autobuilder.protocol.PromptTokenBudget.estimateTokens(out)).isLessThanOrEqualTo(3_000);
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
    @DisplayName("words in an adopted file nothing has changed are not taken for the work being present")
    void unchangedAdoptedFilesAreNotEvidence() {
        CycleContextData c = scanned();
        assertThat(EvolutionProtocolContract.currentImplementationStatusBlock(c)).contains("#NoDiff");
        assertThat(EvolutionProtocolContract.currentImplementationStatusBlock(c,
                p -> p.equals("src/main/java/a/GoalPlannerService.java"))).isNull();
        assertThat(EvolutionProtocolContract.currentImplementationStatusBlock(c, p -> false)).contains("#NoDiff");
    }
}
