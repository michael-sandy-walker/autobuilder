package com.walpro.autobuilder.core.merge;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.run.goal.GoalView;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.goal.InputComparison;
/**
 * T4-EG slice 4: a kept import's goals join the project's one tree. Structure first, the model only for what structure
 * leaves open; no second root; what the merged code already meets stays quiet.
 */
class GoalUnifierTest {

    @TempDir
    Path base;

    private final ObjectMapper mapper = new ObjectMapper();
    private final com.walpro.autobuilder.goal.GoalAdoptionService comparison =
            mock(com.walpro.autobuilder.goal.GoalAdoptionService.class);
    private GoalFixture goals;
    private String intent;

    @BeforeEach
    void setUp() throws Exception {
        goals = PlannerJournals.planner(new FileService(base.toString(), mapper), mock(GoalGraphService.class),
                mock(GoalPlannerConfigProperties.class));
        com.walpro.autobuilder.testsupport.TreeSync.of(goals).load();
        Commands.of(goals).addInitialGoal("root", "A library API.");
        Commands.of(goals).addSubGoal("books", "Implement POST /books and GET /books", false);
        Commands.of(goals).setAcceptanceCriteria("books", List.of("POST /books returns 201", "GET /books lists all books"));
        Commands.of(goals).addSubGoal("members", "Implement the Member domain model", false);
        intent = com.walpro.autobuilder.testsupport.Commands.of(goals).landIntent("input-2", "Use the other project", List.of("the project uses its reader"));
    }

    private JsonNode tree(String json) throws Exception {
        return mapper.readTree(json);
    }

    private List<GoalView> broughtBy(String inputId) {
        return goals.getAllGoals().stream().filter(g -> g.getMetadata() != null && inputId.equals(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get("inputId")))
                .filter(g -> !g.getId().equals(intent)).toList();
    }

    @Test
    void theImportsRootIsNotCopied_aGoalWithTheSameTextIsUnified_noNodeAdded() throws Exception {
        int before = goals.getAllGoals().size();
        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"A library API.","status":"COMPLETED","subGoals":[
                  {"id":"b","description":"Implement POST /books and  GET /books.","status":"COMPLETED","subGoals":[]}]}"""), intent);

        assertThat(goals.getAllGoals()).hasSize(before);
        assertThat(goals.getAllGoals()).filteredOn(g -> g.getDescription().startsWith("A library API")).hasSize(1);
        verify(comparison, never()).sameWork(any(), any(), any());
    }

    @Test
    void criteriaThatLargelyAgreeUnify_andTheMetOnesItLacksAreBanked() throws Exception {
        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"x","status":"COMPLETED","subGoals":[
                  {"id":"b","description":"Books endpoints","status":"COMPLETED",
                   "metadata":{"acceptanceCriteria":["POST /books returns 201","GET /books lists all books","GET /books/{id} returns 404 when absent"],
                               "criteriaPassStatus":{"1":true,"2":true,"3":true}},"subGoals":[]}]}"""), intent);

        GoalView books = goals.getGoalById("books");
        assertThat(broughtBy("input-2")).isEmpty();
        @SuppressWarnings("unchecked")
        List<Object> criteria = (List<Object>) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(books).get("acceptanceCriteria");
        assertThat(criteria).contains("GET /books/{id} returns 404 when absent");
        assertThat(goals.getCriteriaPassStatus(books)).containsEntry(criteria.indexOf("GET /books/{id} returns 404 when absent") + 1, true);
    }

    @Test
    void structureLeavesItOpen_theModelDecides_onlyAgainstTheClosestGoals() throws Exception {
        when(comparison.sameWork(any(), argThat(i -> i != null && i.text().contains("Member domain model")), any())).thenReturn(true);

        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"x","status":"COMPLETED","subGoals":[
                  {"id":"m","description":"Create the Member domain class","status":"COMPLETED","subGoals":[]}]}"""), intent);

        assertThat(broughtBy("input-2")).isEmpty();
        verify(comparison).sameWork(any(), argThat(i -> i != null && i.text().contains("Member domain model")), argThat(i -> i != null && i.text().contains("Member domain class")));
        verify(comparison, never()).sameWork(any(), argThat(i -> i != null && i.text().contains("POST /books")), any());
    }

    @Test
    void aGoalThatMatchesNothingIsAddedUnderItsParentsCounterpart_metWorkLandsCompleted_givenUpIsNotBrought() throws Exception {
        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"x","status":"COMPLETED","subGoals":[
                  {"id":"b","description":"Implement POST /books and GET /books","status":"COMPLETED","subGoals":[
                    {"id":"c","description":"Reject a title over 120 characters","status":"COMPLETED",
                     "metadata":{"acceptanceCriteria":["a 121-character title is refused with 400"],"criteriaPassStatus":{"1":true}},"subGoals":[]},
                    {"id":"d","description":"Paginate the book list","status":"ACTIVE","subGoals":[]}]},
                  {"id":"e","description":"Export the catalogue as XML","status":"GIVEN_UP","subGoals":[]}]}"""), intent);

        List<GoalView> added = broughtBy("input-2");
        assertThat(added).extracting(GoalView::getDescription)
                .containsExactlyInAnyOrder("Reject a title over 120 characters", "Paginate the book list");
        assertThat(added).allSatisfy(g -> assertThat(g.getParentId()).as("under the unified goal's counterpart").isEqualTo("books"));
        assertThat(added).filteredOn(g -> g.getDescription().startsWith("Reject")).singleElement()
                .satisfies(g -> assertThat(g.getStatus()).as("already met stays quiet").isEqualTo(GoalStatus.COMPLETED));
        assertThat(added).filteredOn(g -> g.getDescription().startsWith("Paginate")).singleElement()
                .satisfies(g -> assertThat(g.getStatus()).isEqualTo(GoalStatus.ACTIVE));
        assertThat(goals.getAllGoals()).noneMatch(g -> g.getDescription().startsWith("Export the catalogue"));
    }

    @Test
    void anUnmatchedTopGoalGoesUnderTheIntentGoal_withFreshIds() throws Exception {
        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"x","status":"COMPLETED","subGoals":[
                  {"id":"src-1","description":"Read CSV rows","status":"ACTIVE","subGoals":[]}]}"""), intent);

        assertThat(broughtBy("input-2")).singleElement().satisfies(g -> {
            assertThat(g.getParentId()).isEqualTo(intent);
            assertThat(g.getId()).as("a fresh id, never the source project's").isNotEqualTo("src-1");
            assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g)).extractingByKey("sourceGoalId").isEqualTo("src-1");
        });
    }

    @Test
    void theImportRootsMetCriteriaAreBankedOnTheIntentGoal() throws Exception {
        new GoalUnifier(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), comparison, "spec", "input-2").unify(tree("""
                {"id":"r","description":"x","status":"COMPLETED",
                 "metadata":{"acceptanceCriteria":["the reader reads lines","the reader skips blanks"],"criteriaPassStatus":{"1":true,"2":false}},
                 "subGoals":[]}"""), intent);

        GoalView g = goals.getGoalById(intent);
        @SuppressWarnings("unchecked")
        List<Object> criteria = (List<Object>) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get("acceptanceCriteria");
        assertThat(criteria).contains("the reader reads lines").doesNotContain("the reader skips blanks");
        assertThat(goals.getCriteriaPassStatus(g)).containsEntry(criteria.indexOf("the reader reads lines") + 1, true);
    }
}
