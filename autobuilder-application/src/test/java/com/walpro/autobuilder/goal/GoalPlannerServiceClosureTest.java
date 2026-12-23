package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.BootLooks;
import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.build.ProtectedPaths;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.SeedRequirements;
import com.walpro.autobuilder.run.goal.SeedObligationsFile;
@ExtendWith(MockitoExtension.class)
public class GoalPlannerServiceClosureTest {

    @Mock private FileService fileService;
    @Mock private GoalGraphService goalGraphService;
    @Mock private GoalPlannerConfigProperties goalPlannerConfig;

    @Test
    void closureRequestsPauseWhenItsRequiredTestCannotBeWritten(@TempDir Path project) throws IOException {
        String pom = "<project/>";
        Files.createDirectories(project.resolve("output"));
        Files.writeString(project.resolve("output/pom.xml"), pom);
        when(fileService.getRootDir()).thenReturn(project);
        when(fileService.exists(anyString())).thenAnswer(call -> ProtectedPaths.PATH.equals(call.getArgument(0)));
        when(fileService.readString(ProtectedPaths.PATH)).thenReturn("src/test/**\n");
        String obligation = "Gadget.describe(part) is covered by a test in the project's own test suite";
        when(fileService.readFile(SeedObligationsFile.PATH)).thenReturn(SeedObligationsFile.render(
                obligation, List.of(obligation, "rule: Keep the operator's original test.")));
        var service = derivedClosureService(obligation, null, null);
        service.setProtectedPaths(new ProtectedPaths(fileService));
        var verifier = mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("pom.xml", pom, "src/test/java/shop/GadgetTest.java", """
                        package shop;
                        import org.junit.jupiter.api.Test;
                        class GadgetTest {
                            @Test void unrelated() {}
                        }
                        """)).build());

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals()).hasSize(2);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).unanswerableAtClosure()).hasValueSatisfying(reason ->
                assertThat(reason).contains("protects all Maven test sources", "Gadget.describe"));
        verifyNoInteractions(verifier);
    }

    @Test
    void promoteCurrentSubGoal_doesNotAutoCloseAncestors_advancesToParentThenNextLeaf() throws IOException {
        doNothing().when(fileService).writeFile(anyString(), anyString());
        doNothing().when(goalGraphService).setState(anyString(), any());
        doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        // Build goal tree:
        // root(G) -> parent(P) -> leaves(A,B)
        // root(G) -> X (active)
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);

        GoalEntity parent = new GoalEntity("P", "parent", "planner", GoalType.SUBGOAL, "G");
        parent.setStatus(GoalStatus.ACTIVE);

        GoalEntity leafA = new GoalEntity("A", "leafA", "planner", GoalType.SUBGOAL, "P");
        leafA.setStatus(GoalStatus.ACTIVE);

        GoalEntity leafB = new GoalEntity("B", "leafB", "planner", GoalType.SUBGOAL, "P");
        leafB.setStatus(GoalStatus.COMPLETED);

        GoalEntity leafX = new GoalEntity("X", "leafX", "planner", GoalType.SUBGOAL, "G");
        leafX.setStatus(GoalStatus.ACTIVE);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(parent.getId(), parent);
        goalMap.put(leafA.getId(), leafA);
        goalMap.put(leafB.getId(), leafB);
        goalMap.put(leafX.getId(), leafX);

        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "A");

        boolean adopted = Progression.of(service).promoteCurrentSubGoal();

        assertThat(adopted).isTrue();

        // Leaf A completed
        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.COMPLETED);

        // Parent is NOT auto-closed; it becomes the next current subgoal (closure is explicit)
        assertThat(service.getGoalById("P").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("P");

        // Root remains open because X is still active
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);

        // Graph completion invoked only for A (P is not completed yet)
        verify(goalGraphService, times(1)).markCompleted("A");
        verify(goalGraphService, never()).markCompleted("P");

        // If we promote once more, P completes and we advance to X
        Progression.of(service).promoteCurrentSubGoal();

        assertThat(service.getGoalById("P").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("X");

        verify(goalGraphService, times(1)).markCompleted("P");
    }

    @Test
    void autoCompleteRoot_completedWithoutCriteria_passes() throws IOException {
        // 2026-06-11 23:57 terminal: 2 of the 4 final closure blockers were COMPLETED goals
        // whose only fault was declaring no acceptance criteria — the evaluation that promoted
        // them was the observation. GIVEN_UP without criteria stays a blocker (abandoned work,
        // no observation of coverage).
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    /**
     * T4-MN: a given-up required subgoal blocks the root whatever its bank says -- all criteria banked, or only
     * planner-authored ones unmet (run 19's shape). The journal holds it FAILED, and the kernel fulfils no root over a
     * failed required subgoal; the planner does not close the root around it.
     */
    @Test
    void autoCompleteRoot_aGivenUpRequiredSubgoalBlocks_whateverItsBankSays() throws IOException {
        for (boolean authoredOnly : new boolean[] {false, true}) {
            lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
            lenient().doNothing().when(goalGraphService).setState(anyString(), any());
            GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

            GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
            root.setStatus(GoalStatus.ACTIVE);
            GoalEntity done = new GoalEntity("S", "loans endpoint", "planner", GoalType.SUBGOAL, "G");
            done.setStatus(GoalStatus.COMPLETED);
            GoalEntity givenUp = new GoalEntity("A", "validate ids are strings", "planner", GoalType.SUBGOAL, "G");
            givenUp.setStatus(GoalStatus.GIVEN_UP);
            com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(givenUp, "acceptanceCriteria", java.util.List.of("bookId is validated as a string"));
            givenUp.getMetadata().put("criteriaPassStatus", Map.of("1", !authoredOnly));
            if (authoredOnly) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(givenUp, "criteriaBinding", Map.of("1", "AUTHORED"));

            Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
            goalMap.put(root.getId(), root);
            goalMap.put(done.getId(), done);
            goalMap.put(givenUp.getId(), givenUp);
            com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
            com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

            Progression.of(service).autoCompleteRootIfSatisfied();

            assertThat(service.getGoalById("G").getStatus()).as(authoredOnly ? "authored-only unmet" : "all banked")
                    .isEqualTo(GoalStatus.GIVEN_UP);
        }
    }

    @Test
    void autoCompleteRoot_givenUpWithoutCriteria_blocks() throws IOException {
        // The other half of the test above, on a tree of its own (one root per project journal): a criteria-less GIVEN_UP leaf blocks.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);
        GoalEntity abandoned = new GoalEntity("U", "given up, criteria-less", "planner", GoalType.SUBGOAL, "G");
        abandoned.setStatus(GoalStatus.GIVEN_UP);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        goalMap.put(abandoned.getId(), abandoned);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void countUnmetCriteria_authoredUnmet_earnNoRetryBudget() throws IOException {
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity g = new GoalEntity("X", "mixed goal", "planner", GoalType.SUBGOAL, "G");
        g.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, "acceptanceCriteria", java.util.List.of(
                "spec-bound unmet", "authored unmet", "spec-bound met"));
        g.getMetadata().put("criteriaPassStatus", Map.of("1", false, "2", false, "3", true));
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, "criteriaBinding", Map.of("2", "AUTHORED"));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(g.getId(), g);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);

        // Only the spec-bound unmet criterion counts toward retry budget.
        assertThat(service.countUnmetCriteria("X")).isEqualTo(1);
    }

    @Test
    void setAcceptanceCriteria_buildFixGoal_stampsAllAuthored_withoutLlm() throws IOException {
        // Deterministic pre-pass: BUILD_FIX criteria are gate-owned build-status facts — run
        // 19's root-blocker ("integer return values handled as strings where required") was
        // minted exactly here, from a transient compile diagnostic. No LLM involved.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity bf = new GoalEntity("B", "[BUILD_FIX] resolve incompatible types", "planner", GoalType.SUBGOAL, "G");
        bf.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(bf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE, com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(bf.getId(), bf);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Commands.of(service).setAcceptanceCriteria("B", java.util.List.of(
                "LoanService.java compiles without incompatible types errors",
                "All integer return values are handled as strings where required"));

        @SuppressWarnings("unchecked")
        Map<String, String> binding = (Map<String, String>) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(bf).get("criteriaBinding");
        assertThat(binding).containsEntry("1", "AUTHORED").containsEntry("2", "AUTHORED");
    }

    @Test
    void autoCompleteRoot_closedButUnmetBlocker_reopensOnce_thenGivesUpHonestly() throws IOException {
        // Run 18 (2026-07-06): the #NoDiff promotion raced ahead of its criteria check; the ✗
        // banked seconds later left a COMPLETED blocker with unmet criteria, and T2-DR gave the
        // ROOT up on work nothing ever retried — false give-up #4, on behaviour that ground-
        // truthed as working. The contradiction must reopen the blocker (once, bank kept);
        // the root gives up only when the blocker is honestly terminal.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity closedUnmet = new GoalEntity("C", "closed but unmet", "planner", GoalType.SUBGOAL, "G");
        closedUnmet.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(closedUnmet, "acceptanceCriteria", java.util.List.of("returns 422 when the limit is exceeded", "returns 201 on success"));
        closedUnmet.getMetadata().put("criteriaPassStatus", Map.of("1", false, "2", true));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(closedUnmet.getId(), closedUnmet);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        // Root NOT given up; the blocker is reopened. T4-MN: the journal's reopen clears the bank (reopened work earns
        // its closure again, GoalEntityMapping.applyCommittedStatus); the run-9 oscillation is held by the reopen count.
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("C").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(closedUnmet.getMetadata().get(GoalWorkingState.CLOSURE_EDGE_REOPENS)).isEqualTo(1);

        // Second contradiction on the same goal: closed again, then a late ✗ banked -- honest give-up.
        Progression.of(service).markGoalCompleted("C");
        closedUnmet.getMetadata().put("criteriaPassStatus", Map.of("1", false, "2", true));
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("C").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_givenUpBlocker_reopensOnceWhenTheOperatorsSuiteImprovedSinceItsGiveUp() throws IOException {
        // T6-T, field52 run 1: the skeleton item was given up at 6 failing; two minutes later a
        // sibling's merge took the suite to 4, and the root was given up over the item -- judged on
        // a tree that no longer existed. Reopen it once on the new tree; give up honestly after.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        var suite = mock(com.walpro.autobuilder.build.OperatorSuiteMeasure.class);
        service.setSuiteMeasure(suite);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity item = new GoalEntity("S", "implement the skeleton item", "planner", GoalType.SUBGOAL, "G");
        item.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, "acceptanceCriteria", java.util.List.of("the grind detector's tests pass"));
        item.getMetadata().put("criteriaPassStatus", Map.of("1", false));
        item.getMetadata().put(GoalWorkingState.STAGNATING_CYCLES, 7);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(item.getId(), item);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        when(suite.ofTree()).thenReturn(new com.walpro.autobuilder.run.build.TreeTestMeasure(true, 6));
        Progression.of(service).markGoalGivenUp("S");
        assertThat(item.getMetadata()).containsEntry("suiteAtGiveUpFailing", 6);

        // A sibling's merge takes the suite from 6 failing to 4.
        when(suite.ofTree()).thenReturn(new com.walpro.autobuilder.run.build.TreeTestMeasure(true, 4));
        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("S").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(item.getMetadata()).containsEntry("suiteMovedReopens", 1)
                .containsEntry("cumulativeStagnatingCycles", 0);

        // Given up again, and the suite moves again: once only -- the root gives up honestly.
        Progression.of(service).markGoalGivenUp("S");
        when(suite.ofTree()).thenReturn(new com.walpro.autobuilder.run.build.TreeTestMeasure(true, 2));
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void autoCompleteRoot_givenUpBlocker_staysGivenUpWhenTheSuiteDidNotImprove() throws IOException {
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        var suite = mock(com.walpro.autobuilder.build.OperatorSuiteMeasure.class);
        service.setSuiteMeasure(suite);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity item = new GoalEntity("S", "implement the skeleton item", "planner", GoalType.SUBGOAL, "G");
        item.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, "acceptanceCriteria", java.util.List.of("the grind detector's tests pass"));
        item.getMetadata().put("criteriaPassStatus", Map.of("1", false));
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(item.getId(), item);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        when(suite.ofTree()).thenReturn(new com.walpro.autobuilder.run.build.TreeTestMeasure(true, 6));
        Progression.of(service).markGoalGivenUp("S");
        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(item.getMetadata()).doesNotContainKey("suiteMovedReopens");
    }

    @Test
    void autoCompleteRoot_depthFirst_absorbsExtraOriginGivenUpLeaf() throws IOException {
        // T2-EI: the 2026-06-24 depth-first run died when a lone GIVEN_UP *extra* leaf (a nested,
        // unrequested unit-test subgoal) became the sole root blocker. Under depth-first, an
        // EXTRA-origin closure failure must be absorbed (not doom the root); a REQUIRED-origin
        // failure must still block. See [[project-t2ei-design-note]] (P3).
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        // A required, completed-criteria-less subgoal (passes closure).
        GoalEntity done = new GoalEntity("D", "completed required work", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "required");
        // An EXTRA-origin GIVEN_UP leaf (would block, criteria-less) — must be absorbed under depth-first.
        GoalEntity extraLeaf = new GoalEntity("E", "unrequested unit test", "planner", GoalType.SUBGOAL, "D");
        extraLeaf.setStatus(GoalStatus.GIVEN_UP);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(extraLeaf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "extra");

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        goalMap.put(extraLeaf.getId(), extraLeaf);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();
        // EXTRA failure absorbed → root completes on the surviving required work.
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_depthFirst_aRequiredGivenUpLeafBlocks() throws IOException {
        // The other half of the test above, on a tree of its own: the same leaf REQUIRED blocks the root even under depth-first.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed required work", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "required");
        GoalEntity requiredLeaf = new GoalEntity("E", "unrequested unit test", "planner", GoalType.SUBGOAL, "D");
        requiredLeaf.setStatus(GoalStatus.GIVEN_UP);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(requiredLeaf, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "required");

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        goalMap.put(requiredLeaf.getId(), requiredLeaf);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void autoCompleteRoot_structureQuery_blocksClosureAndInjectsMissingEndpoint() throws IOException {
        // T2-EI D2 (P5): the deterministic endpoint-surface query at the closure edge. The root
        // spec names POST /loans; the output has no such mapping — closure must refuse and inject
        // the endpoint as a REQUIRED work item instead of completing (false completion #2 shape).
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .cycleName("structure-query-test")
                .previousOutput(Map.of("src/main/java/BookController.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/books")
                        public class BookController {
                            @PostMapping
                            public String create(@RequestBody String b) { return b; }
                        }
                        """))
                .build());

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /books creates a book. POST /loans creates a loan.",
                "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement POST /books", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        // Root NOT completed; the missing endpoint became a REQUIRED work item.
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        GoalEntity injected = service.allGoalEntities().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL)
                .filter(g -> g.getDescription() != null && g.getDescription().contains("POST /loans"))
                .findFirst().orElse(null);
        assertThat(injected).isNotNull();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(injected).get(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN))
                .isEqualTo("required");
    }

    @Test
    void autoCompleteRoot_structureQuery_completesWhenEndpointSurfaceCovered() throws IOException {
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .cycleName("structure-query-test")
                .previousOutput(Map.of("src/main/java/Controllers.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        public class Controllers {
                            @PostMapping("/books")
                            public String book(@RequestBody String b) { return b; }
                            @PostMapping("/loans")
                            public String loan(@RequestBody String l) { return l; }
                        }
                        """,
                        // T4-CV: this test isolates "endpoint surface covered → completes", so the
                        // fixture must be complete in the other respect closure now checks — a
                        // spec naming endpoints also demands an artifact that can start.
                        "src/main/java/App.java",
                        "package a; public class App { public static void main(String[] a) {} }"))
                .build());

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /books creates a book. POST /loans creates a loan.",
                "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement both endpoints", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    // T4-CZ: the SAME requirement, demanded mid-run. Seven of seven artifact-build-failed runs died
    // on "Unable to find main class", five consecutively, each with no entry point anywhere and each
    // having never emptied its backlog — so the closure-edge check below never ran. These tests pin
    // that the mid-run path fires while a subgoal is still ACTIVE, which is exactly the state
    // autoCompleteRootIfSatisfied early-returns on.

    @Test
    void requireEntryPointNow_firesWhileASubgoalIsStillActive() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());

        GoalEntity root = new GoalEntity("G", "Library service. POST /books creates a book.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity busy = new GoalEntity("A", "Implement the endpoint", "planner", GoalType.SUBGOAL, "G");
        busy.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(busy.getId(), busy);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        assertThat(service.requireEntryPointNow(Map.of("src/main/java/a/BookService.java",
                "package a;\npublic class BookService { }\n"))).isTrue();

        GoalEntity injected = service.allGoalEntities().stream()
                .filter(g -> com.walpro.autobuilder.build.EntryPointScan
                        .MISSING_ENTRY_POINT_WORK_ITEM.equals(g.getDescription()))
                .findFirst().orElse(null);
        assertThat(injected).as("entry-point requirement injected mid-run").isNotNull();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(injected).get("acceptanceCriteria"))
                .isEqualTo(List.of(com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION));
        // The subgoal that blocks closure is untouched — this adds a requirement, it does not steal
        // the run's attention from what it was doing.
        assertThat(service.getGoalById("A").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void requireEntryPointNow_silentWhenAnEntryPointAlreadyExists() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());

        GoalEntity root = new GoalEntity("G", "Library service. POST /books creates a book.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity busy = new GoalEntity("A", "Implement the endpoint", "planner", GoalType.SUBGOAL, "G");
        busy.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(busy.getId(), busy);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        assertThat(service.requireEntryPointNow(Map.of("src/main/java/a/App.java",
                "package a;\n@SpringBootApplication\npublic class App {\n"
                + "  public static void main(String[] args) { }\n}\n"))).isFalse();
    }

    @Test
    void requireEntryPointNow_demandsNothingOfASpecThatNamesNoEndpoints() throws IOException {
        // Self-gating, same rule as the closure-edge check: a library target is entitled to have no
        // entry point, and this must hold no opinion about it.
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());

        GoalEntity root = new GoalEntity("G", "A reusable date-formatting library. No HTTP surface.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity busy = new GoalEntity("A", "Implement the endpoint", "planner", GoalType.SUBGOAL, "G");
        busy.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(busy.getId(), busy);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        assertThat(service.requireEntryPointNow(Map.of("src/main/java/a/Util.java",
                "package a;\npublic class Util { }\n"))).isFalse();
    }

    @Test
    void requireEntryPointNow_isIdempotent_soAnIntervalCheckCannotMintTwins() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());

        GoalEntity root = new GoalEntity("G", "Library service. POST /books creates a book.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity busy = new GoalEntity("A", "Implement the endpoint", "planner", GoalType.SUBGOAL, "G");
        busy.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(busy.getId(), busy);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Map<String, String> noEntryPoint = Map.of("src/main/java/a/S.java", "package a;\npublic class S { }\n");

        assertThat(service.requireEntryPointNow(noEntryPoint)).isTrue();
        service.requireEntryPointNow(noEntryPoint);
        service.requireEntryPointNow(noEntryPoint);

        long items = service.getAllGoals().stream()
                .filter(g -> com.walpro.autobuilder.build.EntryPointScan
                        .MISSING_ENTRY_POINT_WORK_ITEM.equals(g.getDescription()))
                .count();
        assertThat(items).as("one requirement, however often the interval asks").isEqualTo(1);
    }

    @Test
    void autoCompleteRoot_specNamesEndpointsButNothingCanStart_blocksAndInjectsEntryPointWorkItem()
            throws IOException {
        // T4-CV, from run 2026-07-27_19-37-42: 65 cycles, 10 merges, every spec resource
        // represented by a controller — and no entry point anywhere, so packaging died at
        // "Unable to find main class". Six recorded runs share that shape. Nothing required one:
        // PackageGate sits BEHIND this check, and the T2-EQ rescue only covers halt terminals
        // while these runs end on the deadline.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .cycleName("entry-point-test")
                .previousOutput(Map.of("src/main/java/Controllers.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        public class Controllers {
                            @PostMapping("/books")
                            public String book(@RequestBody String b) { return b; }
                        }
                        """))
                .build());

        GoalEntity root = new GoalEntity("G", "Library service. POST /books creates a book.",
                "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement the endpoint", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        GoalEntity injected = service.allGoalEntities().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE
                        && com.walpro.autobuilder.build.EntryPointScan
                        .MISSING_ENTRY_POINT_WORK_ITEM.equals(g.getDescription()))
                .findFirst().orElse(null);
        assertThat(injected).as("entry-point work item injected").isNotNull();
        // Banked with its own done-when, so promotion never falls back to description-as-criterion.
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(injected).get("acceptanceCriteria"))
                .isEqualTo(List.of(com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION));
    }

    @Test
    void autoCompleteRoot_specNamesNoEndpoints_demandsNoEntryPoint() throws IOException {
        // Self-gating: a library or batch target legitimately has no entry point, so a spec that
        // names no served surface gets no opinion.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .cycleName("no-endpoints-test")
                .previousOutput(Map.of("src/main/java/Util.java", "package a; public class Util {}"))
                .build());

        GoalEntity root = new GoalEntity("G", "Provide a string formatting utility library.",
                "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement the formatter", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_specTracedNestedSubgoalIsRequiredAndBlocks() throws IOException {
        // The other mis-bin direction: a subgoal naming a spec-declared endpoint is REQUIRED even
        // when the origin stamp says extra (late/nested addition) — its failure must still block.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        Commands.of(service).setSpecTraceability(new SpecTraceability(
                new com.walpro.autobuilder.structure.EndpointSurfaceQuery()));

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /books creates a book. POST /loans creates a loan.",
                "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement POST /books", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        // T4-MD D2: decided where the goal is defined (nested, so the old position rule said extra), not at closure.
        Commands.of(service).addSubGoal("L", "Implement POST /loans", false, "D", "planner", null);
        assertThat(com.walpro.autobuilder.goal.GoalTree.isExtraOrigin(service.goalEntity("L"))).isFalse();
        Progression.of(service).markGoalGivenUp("L");
        done.setStatus(GoalStatus.COMPLETED); // its own work done; the nested goal failed

        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void addSubGoal_requirednessFromTheSpecification_notFromPosition() throws IOException {
        // T4-MD D2 replaced T2-EI D1's position rule: a goal created without criteria is required wherever it sits;
        // unrequested test work (T4-BT: the spec names no tests) is optional wherever it sits.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        // Top-level planner subgoal → REQUIRED
        Commands.of(service).addSubGoal("top", "Implement the Book resource", false, "G", "planner", null);
        assertThat(com.walpro.autobuilder.goal.GoalTree.isExtraOrigin(service.goalEntity("top"))).isFalse();

        // Nested under a subgoal, no criteria yet → REQUIRED
        Commands.of(service).addSubGoal("nested", "Implement the loan resource", false, "top", "planner", null);
        assertThat(com.walpro.autobuilder.goal.GoalTree.isExtraOrigin(service.goalEntity("nested"))).isFalse();

        // Test work the specification never asks for → EXTRA, also at the top level
        Commands.of(service).setSpecTraceability(new SpecTraceability(new com.walpro.autobuilder.structure.EndpointSurfaceQuery()));
        Commands.of(service).addSubGoal("tests", "Add a unit test for the controller", false, "G", "planner", null);
        assertThat(com.walpro.autobuilder.goal.GoalTree.isExtraOrigin(service.goalEntity("tests"))).isTrue();

    }

    @Test
    void admissionCap_holdsSurplusActiveLeaves_currentSelectionPrefersAdmitted() throws IOException {
        // T2-EI count-based admission queue: with cap=2 and 4 active leaves, only the 2 oldest are
        // admitted (selectable as current); the 2 newest are HELD (still ACTIVE, but not worked).
        // The 3-run experiment showed run-C churned because the model front-loaded all resources;
        // the cap bounds the worked set deterministically regardless of how many are proposed.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        when(goalPlannerConfig.getAdmissionCap()).thenReturn(2);

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put("G", root);
        java.time.Instant t0 = java.time.Instant.parse("2026-06-25T00:00:00Z");
        for (int i = 1; i <= 4; i++) {
            GoalEntity leaf = new GoalEntity("L" + i, "leaf" + i, "planner", GoalType.SUBGOAL, "G");
            leaf.setStatus(GoalStatus.ACTIVE);
            leaf.setCreated(t0.plusSeconds(i)); // L1 oldest … L4 newest
            goalMap.put(leaf.getId(), leaf);
        }
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, null);

        // Selection (null current → recovery) must land on an ADMITTED (oldest-2) leaf, never a held one.
        var selected = Progression.of(service).settleCurrentSubGoal();
        assertThat(selected).isNotNull();
        assertThat(selected.getId()).isIn("L1", "L2");

        // getRemainingGoals is intentionally NOT filtered — the backlog-non-empty guard and root
        // closure must still see all 4 active (held leaves block premature completion).
        assertThat(service.getRemainingGoals()).hasSize(4);
        root.setStatus(GoalStatus.ACTIVE);
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE); // held leaves block

        // Control: cap disabled → no holding (selection may be any active leaf).
        when(goalPlannerConfig.getAdmissionCap()).thenReturn(0);
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, null);
        assertThat(Progression.of(service).settleCurrentSubGoal()).isNotNull();
    }

    @Test
    void autoCompleteRoot_packageGateFailure_blocksCompletion_andInjectsWorkItem() throws IOException {
        // T4-AN-8: run-2 terminal artifact (2026-06-12) had no application entry point — every
        // closure check passed but the artifact could not start. The package gate failing at
        // the completion edge must refuse completion and inject the failure as a work item.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.PackageGate packageGate =
                mock(com.walpro.autobuilder.build.PackageGate.class);
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(java.util.Optional.of("Unable to find main class")));
        service.setPackageGate(packageGate);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("Unable to find main class"));

        // The work item declares the requirement as its criterion — not the build-output text
        // (a criteria-less work item gets its blob description declared as criterion at
        // promotion, and the next completion verification blocks on the blob; run 4 2026-07-03).
        GoalEntity workItem = service.allGoalEntities().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("Unable to find main class"))
                .findFirst().orElseThrow();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(workItem).get("acceptanceCriteria"))
                .isEqualTo(java.util.List.of(
                        "The project packages into a startable application artifact without build errors"));

        // T4-CC: the work item carries its originating gate — fixes on it are accepted by
        // re-running the gate, not by the LLM evaluator's opinion.
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(workItem).get(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE))
                .isEqualTo(com.walpro.autobuilder.run.build.BlockerTypes.GATE_PACKAGE);

        // Gate passing → completion proceeds.
        when(packageGate.observePackageable(any())).thenReturn(obs(java.util.Optional.empty()));
        service.getAllGoals().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .map(GoalView::getId).toList()
                .forEach(id -> Progression.of(service).transitionGoal(id, GoalStatus.SUBSUMED, "resolved"));
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_bootGateFailure_blocksCompletion_andInjectsWorkItem() throws IOException {
        // T4-BV: the 2026-07-02/03 fulfilled artifacts passed every static closure gate while
        // their spec-named endpoints were unreachable in the RUNNING application. A boot-gate
        // failure must refuse completion and inject the runtime observation as a work item.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.BootGate bootGate =
                mock(com.walpro.autobuilder.build.BootGate.class);
        // T4-CU: closure calls the three-arg form, handing the gate the tree's SPEC-bound criteria
        // so it can execute them against the artifact it boots.
        when(bootGate.observeForClosure(any(), any(), any(), anyBoolean()))
                .thenReturn(BootLooks.refuted("GET /loans answers 404 — the mapping is not reachable"
                        + " in the running application"));
        service.setBootGate(bootGate);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("GET /loans answers 404"));

        // Gate passing → completion proceeds.
        when(bootGate.observeForClosure(any(), any(), any(), anyBoolean())).thenReturn(BootLooks.saw(java.util.Optional.empty()));
        service.getAllGoals().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .map(GoalView::getId).toList()
                .forEach(id -> Progression.of(service).transitionGoal(id, GoalStatus.SUBSUMED, "resolved"));
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_testSourcePackagingFailure_ensurerFixesPom_completionProceeds() throws IOException {
        // T4-BN-3 at the live edge (2026-07-02 run 2): closure reached 0 required blockers, then
        // the package gate failed on a test source missing the test-framework dependency and the
        // LLM churned to a halt on the injected work item. When the failure is in test sources
        // and the deterministic ensurer modifies the pom, the gate re-verifies once and a now-
        // clean packaging lets completion proceed — no work item injected.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.PackageGate packageGate =
                mock(com.walpro.autobuilder.build.PackageGate.class);
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(java.util.Optional.of(
                        "/x/output/src/test/java/com/example/LoanControllerIntegrationTest.java:[74,6] cannot find symbol: class Test")))
                .thenReturn(obs(java.util.Optional.empty()));
        service.setPackageGate(packageGate);
        // T4-MH: the fix reaches the tree only as the package gate's staged repair.
        when(packageGate.repairTestDependency("completion-edge")).thenReturn(true);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        verify(packageGate).repairTestDependency("completion-edge");
        verify(packageGate, times(2)).observePackageable(any());
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_testSourcePackagingFailure_ensurerCannotHelp_workItemInjected() throws IOException {
        // Ensurer no-op (pom already has the starter / non-Spring project) → the existing
        // injection path proceeds unchanged. A non-test-source failure never consults it.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.PackageGate packageGate =
                mock(com.walpro.autobuilder.build.PackageGate.class);
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(java.util.Optional.of(
                        "/x/output/src/test/java/com/example/LoanControllerIntegrationTest.java:[74,6] cannot find symbol: class Test")));
        service.setPackageGate(packageGate);
        when(packageGate.repairTestDependency(any())).thenReturn(false);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        verify(packageGate, times(1)).observePackageable(any());
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("cannot find symbol"));

        // Main-source failure (no src/test/ path) → ensurer never consulted.
        org.mockito.Mockito.reset(packageGate);
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(java.util.Optional.of("Unable to find main class")));
        service.getAllGoals().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .map(GoalView::getId).toList()
                .forEach(id -> Progression.of(service).transitionGoal(id, GoalStatus.SUBSUMED, "resolved"));
        Progression.of(service).autoCompleteRootIfSatisfied();
        verify(packageGate, never()).repairTestDependency(any());
    }

    @Test
    void autoCompleteRoot_testGateFailure_blocksCompletion_andInjectsWorkItem() throws IOException {
        // T4-AN-2: the 18:00 fulfilled artifact packaged clean but failed 7+ of its own tests.
        // The test gate failing at the completion edge must refuse completion like the package gate.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.TestRunGate testRunGate =
                mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(testRunGate.runForClosure(any(), anyBoolean()))
                .thenReturn(java.util.Optional.of("test suite failing (Tests run: 7, Failures: 7): MemberServiceTest.testGetMemberById"));
        service.setTestRunGate(testRunGate);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        // Root "root" names no tests → testsRequired=false → the work item offers removal of
        // unrepairable self-authored tests as a resolution (run 2's churn-to-halt escape hatch).
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("test suite pass")
                        && g.getDescription().contains("removing test sources that cannot be made to pass"));
    }

    @Test
    void autoCompleteRoot_testGateFailure_specRequiresTests_workItemOffersNoRemoval() throws IOException {
        // When the goal itself calls for tests, deleting them is never a resolution — the work
        // item must stay repair-only (and T4-AN-2b blocks absence separately).
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.build.TestRunGate testRunGate =
                mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(testRunGate.runForClosure(any(), anyBoolean()))
                .thenReturn(java.util.Optional.of("test suite failing (Tests run: 3, Failures: 3)"));
        service.setTestRunGate(testRunGate);

        GoalEntity root = new GoalEntity("G", "REST API with unit tests for every endpoint", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("test suite pass")
                        && !g.getDescription().contains("removing test sources"));
    }

    @Test
    void autoCompleteRoot_unconfirmedCriteria_blocksCompletion_andInjectsWorkItem() throws IOException {
        // T4-BP step 3: the 2026-06-16 order-checkout artifact compiled and had no tests, and its
        // subgoals' criteria were banked as passed optimistically — but the code was hollow (stub
        // checkout, uncomputed price). The completion edge must re-verify the passing criteria
        // against the current code and refuse completion when one is not positively confirmed.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.blocked(
                        "1 acceptance criterion(s) not confirmed in the current code: POST /carts/{id}/checkout returns an OrderResponse with a computed PriceBreakdown",
                        java.util.List.of("POST /carts/{id}/checkout returns an OrderResponse with a computed PriceBreakdown")));
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        // A subsumed subgoal counts as passing (covered) and carries criteria to re-verify.
        GoalEntity done = new GoalEntity("D", "Implement checkout", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", java.util.List.of("POST /carts/{id}/checkout returns an OrderResponse with a computed PriceBreakdown"));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("not confirmed in the current code"));

        // Verification confirming everything → completion proceeds.
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.getAllGoals().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL && g.getStatus() == GoalStatus.ACTIVE)
                .map(GoalView::getId).toList()
                .forEach(id -> Progression.of(service).transitionGoal(id, GoalStatus.SUBSUMED, "resolved"));
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_criteriaOutsideTheTree_closeOnlyOnTheObjectiveMet_namedOpen() throws IOException {
        // T6-T, rule-extraction run 2026-10-19_01-35-23: three criteria were measurements of another repository
        // copied from the ticket ("the line count in module_closures.py is 14,814"); the verifier asked for a file the
        // tree does not have, and every closure deferred for an hour with the whole suite passing.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        String outside = "the tally measured by tally_tool.py is 18% (asks for tally_tool.py, which this tree does not have)";
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear(
                        java.util.List.of(outside)));
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("A.java", "public class A {}")).build());

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Move the parser", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", java.util.List.of("the tally measured by tally_tool.py is 18%"));
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        ObjectiveMetClosure objective = new ObjectiveMetClosure(new com.walpro.autobuilder.run.Recurrence(0));
        service.setObjectiveMetClosure(objective);
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).as("no test run of the tree: defer").isEqualTo(GoalStatus.ACTIVE);

        com.walpro.autobuilder.build.TestRunGate gate = mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(gate.treeTests()).thenReturn(com.walpro.autobuilder.build.TestRunGate.TreeTests.RAN);
        when(gate.treeFailing()).thenReturn(java.util.Optional.of(java.util.Set.of()));
        objective.setTestRunGate(gate);
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.getGoalById("G").getResolution()).contains("cannot be judged in this tree", "tally_tool.py");
    }

    @Test
    void autoCompleteRoot_judgesTheTreeOnDisk_notTheViewTheCycleStartedWith() throws IOException {
        // cashbook run 2026-10-21_00-53-24: Ledger.java was merged in the cycle whose root closure followed; the closure
        // showed the verifier the files of the cycle's START -- no Ledger.java -- and six criteria it met were refused.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());
        java.nio.file.Path out = java.nio.file.Path.of("output");
        when(fileService.resolveSecurePath("output")).thenReturn(out);
        when(fileService.readFolderContentsResolved(out)).thenReturn(Map.of(
                "src/main/java/org/warp/Coil.java", "package org.warp; public record Coil(int turns) {}",
                "src/main/java/org/warp/Winder.java", "package org.warp; public class Winder { public int wind() { return 1; } }"));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("src/main/java/org/warp/Coil.java", "package org.warp; public record Coil(int turns) {}"))
                .build());

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Add Winder", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", java.util.List.of("Winder.wind() returns 1"));
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, String>> shown = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(verifier, org.mockito.Mockito.atLeastOnce()).verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), shown.capture());
        assertThat(shown.getValue()).containsKey("src/main/java/org/warp/Winder.java");
    }

    @Test
    void autoCompleteRoot_nonSpecBoundGoalCriteria_doNotGateRootCompletion() throws IOException {
        // Run 11 (2026-07-04): a planner-authored structural stepping-stone ("Create ... package",
        // origin-stamped REQUIRED, T4-BT binding UNKNOWN) carried the state-snapshot criterion
        // "No classes or files are present in the package yet" — unconfirmable once code existed —
        // and walled completion verification for the rest of the run. When the spec offers a
        // traceability signal, only criteria of POSITIVELY spec-bound goals reach the verifier.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        Commands.of(service).setSpecTraceability(new SpecTraceability(
                new com.walpro.autobuilder.structure.EndpointSurfaceQuery()));
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        lenient().when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("A.java", "public class A {}")).build());

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /books creates a book.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        // Run 11's exact shape: REQUIRED origin stamp, but no spec binding (UNKNOWN) — the
        // stamp must not put its state-snapshot criterion in front of the verifier.
        GoalEntity structural = new GoalEntity("S", "Create com.example.demo.model.books package",
                "planner", GoalType.SUBGOAL, "G");
        structural.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(structural, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "required");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(structural, "acceptanceCriteria", java.util.List.of("No classes or files are present in the package yet"));
        structural.getMetadata().put("criteriaPassStatus", Map.of("1", true));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(structural.getId(), structural);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        verify(verifier, never()).verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any());
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_specBoundGoalCriteria_stillReachTheVerifier() throws IOException {
        // The narrowing must not weaken the verifier where it matters: criteria on a goal that
        // mentions a spec-declared endpoint stay in the completion re-verification set.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        Commands.of(service).setSpecTraceability(new SpecTraceability(
                new com.walpro.autobuilder.structure.EndpointSurfaceQuery()));
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("A.java", "public class A {}")).build());

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /books creates a book.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity endpointGoal = new GoalEntity("E", "Implement POST /books with validation",
                "planner", GoalType.SUBGOAL, "G");
        endpointGoal.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(endpointGoal, "acceptanceCriteria", java.util.List.of("POST /books returns HTTP 400 when the isbn is invalid"));
        endpointGoal.getMetadata().put("criteriaPassStatus", Map.of("1", true));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(endpointGoal.getId(), endpointGoal);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        org.mockito.ArgumentCaptor<java.util.List<String>> criteriaArg =
                org.mockito.ArgumentCaptor.forClass(java.util.List.class);
        verify(verifier).verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), criteriaArg.capture(), any());
        assertThat(criteriaArg.getValue())
                .containsExactly("POST /books returns HTTP 400 when the isbn is invalid");
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_structureQuery_workItemsCarryMappingExistsCriterion() throws IOException {
        // The D2 work item's description embeds "no request mapping … exists" — as a banked
        // description-as-criterion it is unconfirmable once the endpoint is built (run 11
        // carried it into the completion set). Injection now declares the requirement.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .cycleName("structure-query-test")
                .previousOutput(Map.of("src/main/java/A.java", "public class A {}"))
                .build());

        GoalEntity root = new GoalEntity("G",
                "Library service. POST /loans creates a loan.", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement the model", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        GoalEntity workItem = service.allGoalEntities().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL)
                .filter(g -> g.getDescription() != null && g.getDescription().contains("POST /loans"))
                .findFirst().orElseThrow();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(workItem).get("acceptanceCriteria"))
                .isEqualTo(java.util.List.of("A request mapping for POST /loans exists in the application sources"));
    }

    @Test
    void autoCompleteRoot_buildFixGoalCriteria_neverReachTheCompletionVerifier() throws IOException {
        // BUILD_FIX goals' done-ness is owned by the deterministic gates (T1-DR closes them on a
        // green build; the package/test gates re-prove build health at this same edge). Their
        // criteria are build-status facts the LLM verifier cannot read from source — run 9
        // (2026-07-04): feeding them to T4-BP-3 produced a permanent false block.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity buildFix = new GoalEntity("BF", "[BUILD_FIX] Resolve missing symbol Foo", "system", GoalType.SUBGOAL, "G");
        buildFix.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(buildFix, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE, com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(buildFix, "acceptanceCriteria", java.util.List.of("mvn compile exits 0 with no errors"));

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(buildFix.getId(), buildFix);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        // No criteria reached the verifier (empty passing set skips the call) and the root closed.
        verify(verifier, never()).verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any());
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void setAcceptanceCriteria_criteriaGateItem_keepsTheSpecificationsOwnWordsBinding() throws IOException {
        // T3-CC field defect, run 2026-09-09_23-39-58. The criteria gate injects a [BUILD_FIX]
        // item whose criteria ARE the specification's unmet requirements, verbatim -- in that run
        // "GET /books/{id} returns HTTP 404 when the book is absent", which the seed states word
        // for word. The gate-owned pre-pass stamped them AUTHORED, so slice 1 then declined to
        // verify the specification's own words.
        //
        // The guard for this existed and was inert: setAcceptanceCriteria stamps the binding, and
        // the stamp asks isFromCriteriaGate(metadata), but the caller wrote the marker on the NEXT
        // line. A correct guard consulted before its input exists is an absent guard.
        //
        // ⚠ WHAT THIS TEST DOES AND DOES NOT COVER, because the distinction is the whole defect.
        // It builds the goal with the marker ALREADY set, so it pins the GUARD: given the marker,
        // the spec's words stay binding. It does NOT pin the ORDERING at the injection site --
        // it never drives that site, and it would pass against the buggy code too. The ordering
        // is held by the comment at the call site and by nothing else. Pinning it properly needs
        // a test that drives the T4-BP-3 closure block end to end, which is why the residual is
        // named here rather than left for someone to assume this test covers it.
        doNothing().when(fileService).writeFile(anyString(), anyString());
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);

        GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity item = new GoalEntity("C", "[BUILD_FIX] Implement the unconfirmed acceptance criteria",
                "planner", GoalType.SUBGOAL, "G");
        item.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE, com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX);
        // The marker the injection site must write BEFORE handing over the criteria.
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(item.getId(), item);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Commands.of(service).setAcceptanceCriteria("C", java.util.List.of(
                "GET /books/{id} returns HTTP 404 with {\"message\":\"<reason>\"} when the book is absent"));

        // No AUTHORED stamp: the criteria gate's item is exempt from the gate-owned pre-pass, so
        // the specification's own words stay binding and keep being verified.
        Object binding = com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("C")).get("criteriaBinding");
        if (binding instanceof Map<?, ?> m) {
            assertThat(m.get("1"))
                    .as("a criteria-gate item carries the spec's words; they must not be demoted")
                    .isNotEqualTo("AUTHORED");
        }
    }
    /**
     * T6-T: a work item the criteria gate raised is not marked fulfilled while the verifier that raised it still does
     * not confirm its criteria -- the chain of ladder-rows run 2026-10-06_16-35-49 (fulfilled by a score, refused
     * again by the closure on the identical criteria). With the verifier confirming, it is fulfilled as before.
     */
    @Test
    void aCriteriaGateItemIsNotFulfilledWhileItsVerifierStillDoesNotConfirmIt() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity item = new GoalEntity("C", "[BUILD_FIX] Implement the unconfirmed acceptance criteria", "planner",
                GoalType.SUBGOAL, "G");
        item.setStatus(GoalStatus.ACTIVE);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put("G", root);
        goalMap.put("C", item);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "C");
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData
                .builder().previousOutput(Map.of("src/main/java/zeta/Nib.java", "class Nib {}")).build());
        Commands.of(service).setAcceptanceCriteria("C", java.util.List.of("Nib is one unit wide"));
        com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
                mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.blocked(
                        "1 acceptance criterion(s) not confirmed: Nib is one unit wide", java.util.List.of("Nib is one unit wide")));

        Commands.of(service).saveCriteriaPassStatus("C", new java.util.HashMap<>(Map.of(1, true)));
        assertThat(service.allCriteriaDefinedAndBanked("C")).isTrue();

        Progression.of(service).applyGoalProgress("C", com.walpro.autobuilder.model.GoalProgressState.FULFILLED, "score-based closure");

        assertThat(service.getGoalById("C").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        // field121: left banked, the early exit retried this every cycle, skipping the agents, until the brake halted the run.
        assertThat(service.allCriteriaDefinedAndBanked("C")).as("what the gate refused is not banked").isFalse();
    }

    /**
     * T6-T, rule-extraction run 2026-10-19_12-46-09: with the objective met, the same criteria refused again on an
     * unchanged tree are asked once more without the cache; still refused, the item is let go (and they are stalled);
     * confirmed, it is fulfilled as any confirmed item.
     */
    @Test
    void aCriteriaGateItemRefusedAgainOnAnUnchangedTree_getsASecondReading_thenStallsOrIsFulfilled() throws IOException {
        for (boolean secondConfirms : new boolean[] {false, true}) {
            lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
            GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
            GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
            root.setStatus(GoalStatus.ACTIVE);
            GoalEntity item = new GoalEntity("C", "[BUILD_FIX] Implement the unconfirmed acceptance criteria", "planner",
                    GoalType.SUBGOAL, "G");
            item.setStatus(GoalStatus.ACTIVE);
            com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, com.walpro.autobuilder.run.build.BlockerTypes.GATE_CRITERIA);
            Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
            goalMap.put("G", root);
            goalMap.put("C", item);
            com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
            com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
            com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "C");
            service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData
                    .builder().previousOutput(Map.of("src/main/java/zeta/Nib.java", "class Nib {}")).build());
            Commands.of(service).setAcceptanceCriteria("C", java.util.List.of("Nib is one unit wide", "Nib is blue"));
            var verifier = mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
            service.setCriteriaVerificationService(verifier);
            PlannerJournals.confirmsOnTheSecondLook(verifier);
            var blocked = com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.blocked(
                    "1 acceptance criterion(s) not confirmed: Nib is one unit wide", java.util.List.of("Nib is one unit wide"));
            when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap())).thenReturn(blocked);
            when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap())).thenReturn(secondConfirms
                    ? com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear()
                    : blocked);
            ObjectiveMetClosure objective = new ObjectiveMetClosure(new com.walpro.autobuilder.run.Recurrence(0));
            com.walpro.autobuilder.build.TestRunGate gate = mock(com.walpro.autobuilder.build.TestRunGate.class);
            when(gate.treeTests()).thenReturn(com.walpro.autobuilder.build.TestRunGate.TreeTests.RAN);
            when(gate.treeFailing()).thenReturn(java.util.Optional.of(java.util.Set.of()));
            objective.setTestRunGate(gate);
            service.setObjectiveMetClosure(objective);

            Progression.of(service).applyGoalProgress("C", com.walpro.autobuilder.model.GoalProgressState.FULFILLED, "score-based closure");
            assertThat(service.getGoalById("C").getStatus()).as("first refusal").isEqualTo(GoalStatus.ACTIVE);
            verify(verifier, never()).verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap());

            Progression.of(service).applyGoalProgress("C", com.walpro.autobuilder.model.GoalProgressState.FULFILLED, "score-based closure");
            // T4-MN: a stalled item is not fulfilled -- it stays open, marked, with its stall recorded; a confirming
            // second reading fulfils it, and the journal's close then asks the verifier once more itself.
            assertThat(service.getGoalById("C").getStatus()).as("second refusal, same tree")
                    .isEqualTo(secondConfirms ? GoalStatus.COMPLETED : GoalStatus.ACTIVE);
            verify(verifier, secondConfirms ? times(2) : times(1)).verifySecondOpinion(org.mockito.ArgumentMatchers.any(), anyString(), anyList(), anyMap());
            assertThat(objective.allStalled(java.util.List.of("Nib is one unit wide"))).isEqualTo(!secondConfirms);
            // T4-EC: a let-go stalls ALL the item's criteria -- the reading refused one of two; the root may refuse both
            // (ledger-import-dependency run 2026-10-21_14-42-26: 23 refused by the item's check, 24 by the root's).
            assertThat(objective.allStalled(java.util.List.of("Nib is one unit wide", "Nib is blue"))).isEqualTo(!secondConfirms);
            assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("C")).get(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.LET_GO))
                    .isEqualTo(secondConfirms ? null : Boolean.TRUE);
        }
    }

    /** T4-EC: the coverage review never reopens a work item that was let go with the objective met. */
    @Test
    void coverageReview_doesNotReopenAnItemLetGoWithTheObjectiveMet() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        GoalEntity root = new GoalEntity("G", "root spec", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        String gap = "[BUILD_FIX] Implement the unconfirmed acceptance criteria against the current code -- 1 criterion: Nib is blue";
        GoalEntity letGo = new GoalEntity("C", gap, "planner", GoalType.SUBGOAL, "G");
        letGo.setStatus(GoalStatus.COMPLETED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(letGo, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.LET_GO, Boolean.TRUE);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put("G", root);
        goalMap.put("C", letGo);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        CoverageReviewResult result = service.workItems().injectCoverageGaps(root, java.util.List.of(gap));

        assertThat(result.injected()).isEmpty();
        assertThat(service.getGoalById("C").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    /** T6-T: a banked criterion restating a rule: line is not put to the closure's verifier. */
    @Test
    void autoCompleteRoot_aBankedCriterionRestatingARule_isNotVerified() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());
        String seed = "root spec";
        when(fileService.readFile(SeedObligationsFile.PATH)).thenReturn(SeedObligationsFile.render(seed, java.util.List.of(
                "WidgetQuery answers every route with its widget count",
                "rule: Change only WidgetQuery under src/main/java")));
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        var verifier = mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("A.java", "public class A {}")).build());
        GoalEntity root = new GoalEntity("G", seed, "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Count widgets", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", java.util.List.of(
                "WidgetQuery answers every route with its widget count",
                "Only WidgetQuery under src/main/java/org/ink is changed"));
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");

        Progression.of(service).autoCompleteRootIfSatisfied();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.List<String>> asked = org.mockito.ArgumentCaptor.forClass(java.util.List.class);
        verify(verifier).verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), asked.capture(), any());
        assertThat(asked.getValue()).contains("WidgetQuery answers every route with its widget count")
                .noneMatch(c -> c.startsWith("Only WidgetQuery"));
    }

    /** T6-T: rung1 run 2026-10-19_19-40-28 -- after a let-go the ledger reads clear; the reason still names it. */
    @Test
    void autoCompleteRoot_afterALetGo_theClosingReasonNamesTheStalledCriteria() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).markCompleted(anyString());
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        var verifier = mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any())).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder()
                .previousOutput(Map.of("A.java", "public class A {}")).build());
        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Cover the routes", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.SUBSUMED);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", java.util.List.of("Every widget route is covered by a test"));
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        ObjectiveMetClosure objective = new ObjectiveMetClosure(new com.walpro.autobuilder.run.Recurrence(0));
        objective.stalledOnUnchangedTree(java.util.List.of("Every widget route is covered by a test"));
        service.setObjectiveMetClosure(objective);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.getGoalById("G").getResolution()).contains("closure ledger clear", "let go earlier",
                "Every widget route is covered by a test");
    }

    private GoalFixture inputSaysToUseKnot(String coil) throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));
        String seed = "Answer the failure.\n\nOBJECTIVE: the failure is answered, and the whole suite passes.\n";
        com.walpro.autobuilder.build.TestRunGate passing = mock(com.walpro.autobuilder.build.TestRunGate.class);
        lenient().when(passing.isLive()).thenReturn(true);
        GoalFixture service = derivedClosureService(seed, passing, mock(DerivedTests.class));
        com.walpro.autobuilder.testsupport.Purpose.of(service).requirements();
        String knot = "lib/src/main/java/org/knot/Knot.java";
        String dir = "meta/inputs/" + com.walpro.autobuilder.testsupport.Commands.of(service).addInput("Use knots.", "operator").id();
        lenient().when(fileService.exists(dir + "/uses.txt")).thenReturn(true);
        lenient().when(fileService.readFile(dir + "/uses.txt")).thenReturn(knot + "\n");
        lenient().when(fileService.readFile(dir + "/placed.txt")).thenReturn(knot + "\n");
        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder().previousOutput(Map.of(
                knot, "package org.knot;\npublic class Knot { }\n", "src/main/java/org/warp/Coil.java", coil)).build());
        return service;
    }

    /** field122 closed on a reading over a project that wrote its own version of what the intent said to use. */
    @Test
    void autoCompleteRoot_whatAnIntentSaysToUseUnusedRefusesClosureAndBecomesWork() throws IOException {
        GoalFixture service = inputSaysToUseKnot("package org.warp;\nimport org.knot.Knot;\nclass Coil { }\n");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).unanswerableAtClosure()).as("the run can do this work: nothing halts").isEmpty();
        GoalEntity item = service.allGoalEntities().stream().filter(g -> g.getDescription().contains("Use what the input brought")).findFirst().orElseThrow();
        assertThat(item.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(item).get("acceptanceCriteria")).asList().singleElement().asString().contains("Knot");

        item.setStatus(GoalStatus.COMPLETED);
        item.getMetadata().put("criteriaPassStatus", Map.of("1", true));
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(item, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.LET_GO, true);
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).unanswerableAtClosure()).as("no work can be added: the run halts saying why")
                .hasValueSatisfying(r -> assertThat(r).contains("Knot"));
    }

    /**
     * T1-GV (gradient-flower-field-2): the work item an intent-check refusal raised was marked completed on the
     * evaluation's word while closure kept refusing, and was reopened. It is judged by the intent check itself.
     */
    @Test
    void theIntentChecksWorkItem_isCompletedOnlyWhenTheIntentCheckPasses() throws IOException {
        GoalFixture service = inputSaysToUseKnot("package org.warp;\nimport org.knot.Knot;\nclass Coil { }\n");
        Progression.of(service).autoCompleteRootIfSatisfied();
        GoalEntity item = service.allGoalEntities().stream()
                .filter(g -> g.getDescription().contains("Use what the input brought")).findFirst().orElseThrow();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(item).get(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.INTENT_CHECK)).isEqualTo("true");

        assertThat(Progression.of(service).markGoalCompleted(item.getId())).isInstanceOf(MarkCompletedResult.RefusedClaimRefuted.class);
        assertThat(item.getStatus()).as("Knot is still unused: the evaluation's word does not close it").isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals().stream().filter(g -> g.getDescription().contains("Use what the input brought")).count())
                .as("the item stays the work -- no twin").isEqualTo(1);

        service.setCurrentCycleContext(com.walpro.autobuilder.run.CycleContextData.builder().previousOutput(Map.of(
                "lib/src/main/java/org/knot/Knot.java", "package org.knot;\npublic class Knot { }\n",
                "src/main/java/org/warp/Coil.java", "package org.warp;\nimport org.knot.Knot;\nclass Coil { Knot k; }\n")).build());
        assertThat(Progression.of(service).markGoalCompleted(item.getId())).isInstanceOf(MarkCompletedResult.Completed.class);
        assertThat(item.getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRoot_whatAnIntentSaysToUseUsedDoesNotStandInTheWay() throws IOException {
        GoalFixture service = inputSaysToUseKnot("package org.warp;\nimport org.knot.Knot;\nclass Coil { Knot k; }\n");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    /**
     * T4-EC slice 3: seed-level authority is every input's. A line marked in a LATER input's obligations refuses closure
     * exactly as the seed's own does; read from the seed alone, this root would close.
     */
    @Test
    void autoCompleteRoot_aMarkedLineOfALaterInputRefusesClosureAsTheSeedsOwnDoes() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));
        String seed = "Answer the failure.\n\nOBJECTIVE: the failure is answered, and the whole suite passes.\n";
        String input = "Also answer the timeout.";
        String marked = "answer() names the timeout's limit";
        lenient().when(fileService.readFile(SeedObligationsFile.PATH)).thenThrow(new java.io.IOException("none"));
        lenient().when(fileService.readFile(org.mockito.ArgumentMatchers.startsWith("meta/inputs/")))
                .thenReturn(SeedObligationsFile.render(input, List.of(
                        SeedRequirements.GATE_MARKER + " " + SeedRequirements.GATE_DERIVED + " " + marked)));
        DerivedTests derived = mock(DerivedTests.class);
        when(derived.acceptedRequirements()).thenReturn(java.util.Set.of());
        com.walpro.autobuilder.build.TestRunGate passing = mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(passing.isLive()).thenReturn(true);

        GoalFixture service = derivedClosureService(seed, passing, derived);
        com.walpro.autobuilder.testsupport.Commands.of(service).addInput(input, "operator");
        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(derivedWorkItem(service)).as("the refusal is work first").hasValueSatisfying(g ->
                assertThat(g.getDescription()).contains(marked));
    }

    /**
     * T6-U, field111: receiver-questions closed GOAL_FULFILLED at 14/16 twice on a reading of the one requirement no
     * kept test answered. A line the operator marked for the derived tests is never put to a reading.
     */
    @Test
    void autoCompleteRoot_aDerivedTestLineNoKeptTestAnswersRefusesClosureAndHaltsOnlyWhenNothingElseIsLeft() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));
        String seed = "Answer the failure.\n\nOBJECTIVE: the failure is answered, and the whole suite passes.\n";
        String marked = "answer() answers \"cannot find symbol method indexOf(Window) in record component active\"";
        String other = "A type the sources declare is answered from the sources";
        lenient().when(fileService.readFile(SeedObligationsFile.PATH)).thenReturn(SeedObligationsFile.render(seed, List.of(
                SeedRequirements.GATE_MARKER + " " + SeedRequirements.GATE_DERIVED + " " + marked,
                SeedRequirements.GATE_MARKER + " " + SeedRequirements.GATE_DERIVED + " " + other)));
        DerivedTests derived = mock(DerivedTests.class);
        when(derived.acceptedRequirements()).thenReturn(java.util.Set.of(other));

        // Another gate still refuses (the suite fails): the loop works on, and nothing asks the run to halt.
        com.walpro.autobuilder.build.TestRunGate failing = mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(failing.runForClosure(any(), anyBoolean())).thenReturn(java.util.Optional.of("test suite failing (Tests run: 3, Failures: 1)"));
        GoalFixture working = derivedClosureService(seed, failing, derived);
        Progression.of(working).autoCompleteRootIfSatisfied();
        assertThat(working.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(working).unanswerableAtClosure()).isEmpty();

        // Every other gate lets it close: only the unanswered line is left, so closure is refused. T1-GG: the code can
        // still change, so the first refusal raises work naming the line, and the run goes on.
        com.walpro.autobuilder.build.TestRunGate passing = mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(passing.isLive()).thenReturn(true);
        GoalFixture done = derivedClosureService(seed, passing, derived);
        Progression.of(done).autoCompleteRootIfSatisfied();
        assertThat(done.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(done).unanswerableAtClosure()).as("the work has not had its go: nothing halts").isEmpty();
        GoalEntity item = derivedWorkItem(done).orElseThrow();
        assertThat(item.getDescription()).contains("record component active").doesNotContain(other);
        org.mockito.Mockito.verify(derived).acceptOnProjectCode();

        // Still queued: refused again, no second item, no halt.
        Progression.of(done).autoCompleteRootIfSatisfied();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(done).unanswerableAtClosure()).isEmpty();
        assertThat(subgoalsStartingWith(done, ClosureEvaluator.DERIVED_WORK_ITEM)).hasSize(1);

        // The work had its go and the line is still open: the run halts.
        item.setStatus(GoalStatus.COMPLETED);
        Progression.of(done).autoCompleteRootIfSatisfied();
        assertThat(done.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(done).unanswerableAtClosure()).hasValueSatisfying(r -> assertThat(r).contains("record component active"));
        assertThat(item.getStatus()).as("not reopened: its go is over").isEqualTo(GoalStatus.COMPLETED);

        // The query itself (T4-MD step 3b-6: the closure evaluator's).
        var evaluator = new ClosureEvaluator(new ClosureEvaluator.Checks(null, null, null, passing, null,
                new ClosureEvaluator.Criteria(null, null, null, null, null, derived, null)));
        java.util.Optional<List<String>> open = evaluator.derivedRequirementsNoTestAnswers(() -> com.walpro.autobuilder.testsupport.Purpose.of(done).requirements());
        assertThat(open).contains(List.of(marked));
        when(derived.acceptedRequirements()).thenReturn(java.util.Set.of(marked, other));
        open = evaluator.derivedRequirementsNoTestAnswers(() -> com.walpro.autobuilder.testsupport.Purpose.of(done).requirements());
        assertThat(open).as("every marked line answered by a kept test").isEmpty();
        when(passing.isLive()).thenReturn(false);
        open = evaluator.derivedRequirementsNoTestAnswers(() -> com.walpro.autobuilder.testsupport.Purpose.of(done).requirements());
        assertThat(open).as("the test gate off answers nothing: the lines go to a reading as before").isEmpty();
    }

    /**
     * T1-GG: a dropped test passing on the project's own code is accepted at the completion point, and the line it
     * answers no longer refuses closure -- field112 run 2's correct 16/16 tree, refused to a halt, now closes.
     */
    @Test
    void autoCompleteRoot_aLineAnsweredOnceTheDroppedTestsRunOnTheProjectsCodeDoesNotRefuse() throws IOException {
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));
        String seed = "Answer the failure.\n\nOBJECTIVE: the failure is answered, and the whole suite passes.\n";
        String marked = "answer() answers \"cannot find symbol method indexOf(Window) in record component active\"";
        lenient().when(fileService.readFile(SeedObligationsFile.PATH)).thenReturn(SeedObligationsFile.render(seed, List.of(
                SeedRequirements.GATE_MARKER + " " + SeedRequirements.GATE_DERIVED + " " + marked)));
        DerivedTests derived = mock(DerivedTests.class);
        when(derived.acceptedRequirements()).thenReturn(java.util.Set.of());
        when(derived.acceptOnProjectCode()).thenAnswer(inv -> {
            when(derived.acceptedRequirements()).thenReturn(java.util.Set.of(marked));
            return java.util.Set.of("src/test/java/org/ink/DerivedClaim035Test.java");
        });
        com.walpro.autobuilder.build.TestRunGate passing = mock(com.walpro.autobuilder.build.TestRunGate.class);
        when(passing.isLive()).thenReturn(true);

        GoalFixture service = derivedClosureService(seed, passing, derived);
        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).unanswerableAtClosure()).isEmpty();
        assertThat(derivedWorkItem(service)).as("nothing refused: no work raised").isEmpty();
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    private static java.util.Optional<GoalEntity> derivedWorkItem(GoalFixture service) {
        return subgoalsStartingWith(service, ClosureEvaluator.DERIVED_WORK_ITEM).stream().findFirst();
    }

    @SuppressWarnings("unchecked")
    private static List<GoalEntity> subgoalsStartingWith(GoalFixture service, String prefix) {
        Map<String, GoalEntity> goals = com.walpro.autobuilder.testsupport.PlannerTree.goals(service);
        return goals.values().stream().filter(g -> g.getDescription() != null && g.getDescription().startsWith(prefix)).toList();
    }

    private GoalFixture derivedClosureService(String seed, com.walpro.autobuilder.build.TestRunGate gate,
                                                     DerivedTests derived) {
        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setTestRunGate(gate);
        Commands.of(service).setDerivedTests(derived);
        GoalEntity root = new GoalEntity("G", seed, "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "completed, criteria-less", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(GoalStatus.COMPLETED);
        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        return service;
    }

    /** T1-IE: the closure check reads the gate's observation; a blocker is a failed packaging. */
    private static com.walpro.autobuilder.build.PackageGate.PackageObservation obs(java.util.Optional<String> blocker) {
        return new com.walpro.autobuilder.build.PackageGate.PackageObservation(blocker.isPresent()
                ? com.walpro.autobuilder.run.build.BuildResult.COMPILE_ERROR
                : com.walpro.autobuilder.run.build.BuildResult.COMPILE_OK, blocker, false);
    }
}
