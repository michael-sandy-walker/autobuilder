package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.agent.evaluation.CriteriaGroundingService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.SubgoalOrigin;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.testsupport.PlannerJournals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * T4-MD D2: whether a subgoal's failure blocks the root comes from the specification, decided where its criteria are
 * set and never relaxed once work on it began -- not from where it was created.
 */
class SubgoalRequirednessTest {

    @TempDir Path tempDir;

    private GoalFixture service;
    private CriteriaGroundingService grounding;

    @BeforeEach
    void setUp() throws IOException {
        FileService fileService = mock(FileService.class);
        GoalGraphService graph = mock(GoalGraphService.class);
        GoalPlannerConfigProperties config = mock(GoalPlannerConfigProperties.class);
        Path goalFile = tempDir.resolve("GoalStack.json");
        when(fileService.resolveSecurePath("meta/GoalStack.json")).thenReturn(goalFile);
        when(fileService.existsResolved(goalFile)).thenReturn(false);
        service = PlannerJournals.planner(fileService, graph, config);
        service.setCurrentCycleContext(CycleContextData.builder().build());
        com.walpro.autobuilder.testsupport.TreeSync.of(service).load();
        grounding = mock(CriteriaGroundingService.class);
        Commands.of(service).setCriteriaGroundingService(grounding);
        Commands.of(service).resetInitialGoal("root", "A library service. POST /books creates a book.");
    }

    private SubgoalOrigin origin(String id) {
        return service.goalEntity(id).getOrigin();
    }

    @Test
    void aNestedSubgoalIsRequiredWhenItsCriteriaAreStatedBySpecification() {
        Commands.of(service).addSubGoal("top", "Implement the book resource", false, "root");
        Commands.of(service).addSubGoal("nested", "Fix the book controller's build", false, "top");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, true));

        Commands.of(service).setAcceptanceCriteria("nested", List.of("POST /books answers 201"));

        assertThat(origin("nested")).as("position no longer makes it optional").isEqualTo(SubgoalOrigin.REQUIRED);
    }

    @Test
    void aSubgoalWhoseEveryCriterionTheLoopAuthoredIsOptional() {
        Commands.of(service).addSubGoal("top", "Tidy the book controller", false, "root");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, false, 2, false));

        Commands.of(service).setAcceptanceCriteria("top", List.of("methods are short", "names are consistent"));

        assertThat(origin("top")).as("directly under the root, still optional").isEqualTo(SubgoalOrigin.EXTRA);
    }

    @Test
    void aSubgoalWithoutCriteriaIsRequired() {
        Commands.of(service).addSubGoal("top", "Implement the book resource", false, "root");
        Commands.of(service).addSubGoal("nested", "Implement the loan resource", false, "top");

        assertThat(origin("nested")).isEqualTo(SubgoalOrigin.REQUIRED);
    }

    @Test
    void aGateWorkItemIsRequiredEvenWithAuthoredCriteria() {
        Commands.of(service).addSubGoal("item", "Make the package build", false, "root");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, false));
        Commands.of(service).setAcceptanceCriteria("item", List.of("the package builds"));
        assertThat(origin("item")).isEqualTo(SubgoalOrigin.EXTRA);

        Commands.of(service).updateWorkItem("item", item -> item.withOriginatingGate(
                com.walpro.autobuilder.run.build.BlockerTypes.GATE_PACKAGE));

        assertThat(origin("item")).as("the gate's stamp tightens it").isEqualTo(SubgoalOrigin.REQUIRED);
    }

    @Test
    void requirednessNeverRelaxesOnceWorkBegan() {
        Commands.of(service).addSubGoal("top", "Implement the book resource", false, "root");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, false));
        service.incrementGoalMergeCount("top");

        Commands.of(service).setAcceptanceCriteria("top", List.of("the code reads well"));

        assertThat(origin("top")).as("authored criteria after a merge do not let it go").isEqualTo(SubgoalOrigin.REQUIRED);
    }

    @Test
    void aDividedGoalCarriesItsCriterionsStampAndIsRequiredOnlyWhenTheSpecificationStatesIt() {
        Commands.of(service).addSubGoal("top", "Implement the book resource", false, "root");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, true, 2, false));
        Commands.of(service).setAcceptanceCriteria("top", List.of("POST /books answers 201", "the controller methods are short"));
        clearInvocations(grounding);

        var children = com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("top",
                List.of("POST /books answers 201", "the controller methods are short"));

        assertThat(children).hasSize(2);
        assertThat(origin(children.get(0))).as("a stated criterion").isEqualTo(SubgoalOrigin.REQUIRED);
        assertThat(origin(children.get(1))).as("only a criterion the loop wrote, whatever its source was")
                .isEqualTo(SubgoalOrigin.EXTRA);
        verify(grounding, never()).classifyGrounded(any(), anyString(), anyList());
    }

    @Test
    void aStatedCriterionStaysStatedWhenTheModelWouldNowAnswerOtherwise() {
        Commands.of(service).addSubGoal("top", "Implement the book resource", false, "root");
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, true));
        Commands.of(service).setAcceptanceCriteria("top", List.of("POST /books answers 201"));
        // A second reading after the work failed would now call it the loop's own.
        when(grounding.classifyGrounded(any(), anyString(), anyList())).thenReturn(Map.of(1, false));

        var residue = com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("top", List.of("POST /books answers 201"));

        assertThat(residue).isPresent();
        assertThat(origin(residue.get())).isEqualTo(SubgoalOrigin.REQUIRED);
    }

    @Test
    void aGivenUpRequiredChildBlocksItsParent() {
        Commands.of(service).addSubGoal("parent", "Implement the book resource", false, "root");
        Commands.of(service).addSubGoal("c1", "First part of the book resource", false, "parent");
        Commands.of(service).addSubGoal("c2", "Second part of the book resource", false, "parent");
        Progression.of(service).markGoalCompleted("c1");
        Progression.of(service).markGoalGivenUp("c2");

        Progression.of(service).markGoalCompleted("parent");

        assertThat(service.getGoalById("parent").getStatus()).isNotEqualTo(GoalStatus.COMPLETED);
    }
}
