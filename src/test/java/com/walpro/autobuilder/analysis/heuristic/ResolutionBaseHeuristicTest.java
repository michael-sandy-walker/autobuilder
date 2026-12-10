package com.walpro.autobuilder.analysis.heuristic;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.run.goal.InputEvent;
import com.walpro.autobuilder.goal.purpose.PurposeService;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.analysis.HeuristicOpinion;
/** T1-GX: the merge of a file both projects have keeps what the side its decision named as the base declared. */
class ResolutionBaseHeuristicTest {

    private static final String OURS = "<project><artifactId>app</artifactId><mainClass>com.example.RainbowFrame</mainClass></project>";
    private static final String THEIRS = "<project><artifactId>screensaver</artifactId><mainClass>com.example.Screen</mainClass></project>";

    private final GoalPlannerService planner = mock(GoalPlannerService.class);
    private final PurposeService purpose = mock(PurposeService.class);
    private final FileService files = mock(FileService.class);

    @SuppressWarnings("unchecked")
    private ResolutionBaseHeuristic heuristic() {
        ObjectProvider<GoalPlannerService> goals = mock(ObjectProvider.class);
        when(goals.getIfAvailable()).thenReturn(planner);
        ObjectProvider<FileService> fs = mock(ObjectProvider.class);
        when(fs.getIfAvailable()).thenReturn(files);
        when(planner.purpose()).thenReturn(purpose);
        return new ResolutionBaseHeuristic(goals, fs);
    }

    private void decided(String base) {
        when(planner.getGoalMetadataString("work-1", GoalPlannerService.CONFLICT_ID)).thenReturn("event-1");
        when(purpose.event("event-1")).thenReturn(new InputEvent("event-1", InputEvent.CONFLICT, "input-1", "app/pom.xml",
                null, null, null, "meta/inputs/input-1/held/app/pom.xml", List.of(), InputEvent.DECIDED, InputEvent.FOR_OWN,
                "operator", Instant.now(), "use ours, add what theirs needs", true, base));
    }

    private static CycleContextData writing(String subgoal, String content) {
        return CycleContextData.builder().cycleName("c").currentSubGoalId(subgoal)
                .previousOutput(Map.of("app/pom.xml", OURS))
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation("app/pom.xml", content)), List.of(), "s", "raw"))
                .build();
    }

    private static EvaluationOutcome accepted() {
        return new EvaluationOutcome(0.8, MutationAcceptanceState.ACCEPTED, null, "fine", null);
    }

    @Test
    void underTheMergeWorkItem_aChangeDroppingTheBasesDeclarationsIsRefused_naming_them() {
        decided(InputEvent.FOR_RECEIVING);
        HeuristicOpinion o = heuristic().evaluate(writing("work-1", THEIRS), accepted());

        assertThat(o.mutationState()).isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(o.rationale()).contains("start from this project's own file", "/project/artifactId = app (now screensaver)",
                "/project/mainClass = com.example.RainbowFrame");
    }

    @Test
    void theBroughtSideAsBase_isReadFromTheHeldCopy() throws Exception {
        decided(InputEvent.FOR_INPUT);
        when(files.exists("meta/inputs/input-1/held/app/pom.xml")).thenReturn(true);
        when(files.readFile("meta/inputs/input-1/held/app/pom.xml")).thenReturn(THEIRS);

        assertThat(heuristic().evaluate(writing("work-1", THEIRS), accepted()).mutationState()).isEqualTo(MutationAcceptanceState.NOT_EVALUATED);
        assertThat(heuristic().evaluate(writing("work-1", OURS), accepted()).mutationState())
                .isEqualTo(MutationAcceptanceState.REJECTED);
    }

    @Test
    void noOpinion_withoutABase_onAnotherWorkItem_orOnAnotherFile() {
        decided(null);
        assertThat(heuristic().evaluate(writing("work-1", THEIRS), accepted()).mutationState()).as("a real combination").isEqualTo(MutationAcceptanceState.NOT_EVALUATED);

        decided(InputEvent.FOR_RECEIVING);
        assertThat(heuristic().evaluate(writing("other-work", THEIRS), accepted()).mutationState()).isEqualTo(MutationAcceptanceState.NOT_EVALUATED);
        CycleContextData elsewhere = CycleContextData.builder().cycleName("c").currentSubGoalId("work-1")
                .previousOutput(Map.of("app/pom.xml", OURS))
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation("lib/pom.xml", THEIRS)), List.of(), "s", "raw"))
                .build();
        assertThat(heuristic().evaluate(elsewhere, accepted()).mutationState()).isEqualTo(MutationAcceptanceState.NOT_EVALUATED);
    }
}
