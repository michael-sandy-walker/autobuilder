package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.model.GoalProgressState;
import org.mockito.ArgumentMatchers;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.catchThrowable;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.protocol.RequirementPhrasingNormalizer;
class GoalPlannerServiceTest {

    private GoalPlannerService service;
    private GoalGraphService goalGraphService;
    private GoalPlannerConfigProperties config;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        FileService fileService = mock(FileService.class);
        goalGraphService = mock(GoalGraphService.class);
        config = mock(GoalPlannerConfigProperties.class);

        when(config.isMigrateToGraph()).thenReturn(false);

        doNothing().when(goalGraphService).setState(anyString(), any());
        doNothing().when(goalGraphService).setParent(anyString(), anyString());
        doNothing().when(goalGraphService).markCompleted(anyString());
        doNothing().when(goalGraphService).save(any(GoalEntity.class));

        Path goalFile = tempDir.resolve("GoalStack.json");
        when(fileService.resolveSecurePath("meta/GoalStack.json")).thenReturn(goalFile);
        when(fileService.existsResolved(goalFile)).thenReturn(false);

        service = PlannerJournals.planner(fileService, goalGraphService, config);
        service.setCurrentCycleContext(CycleContextData.builder().build());
        com.walpro.autobuilder.testsupport.TreeSync.of(service).load(); // Manually initialize
    }

    /**
     * T2-DR: helper — declare one acceptance criterion and bank it as passing for each
     * given subgoal. Lets ratio-era tests keep expressing "this work was done" semantics
     * under the observation-ledger closure rule. Apply BEFORE marking the goal terminal.
     */
    private void seedCriteriaPassed(String... goalIds) {
        for (String id : goalIds) {
            Commands.of(service).setAcceptanceCriteria(id, List.of("done"));
            Commands.of(service).saveCriteriaPassStatus(id, java.util.Map.of(1, true));
        }
    }

    @Test
    void addSubGoal_buildFixDescriptionPrefix_stampsBlockerMetadata() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        Commands.of(service).addSubGoal("bf", "[BUILD_FIX] Resolve missing symbol Foo referenced by Bar", false, "root");
        Commands.of(service).addSubGoal("plain", "Implement the Foo feature", false, "root");

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.goalEntity("bf")))
                .containsEntry(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE,
                        com.walpro.autobuilder.run.build.BlockerTypes.BUILD_FIX);
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("plain")))
                .doesNotContainKey(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.BLOCKER_TYPE);
    }

    @Test
    void addSubGoal_defectStatementDescription_normalizedWithProvenance() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        String defect = "GET /loans?memberId={id} endpoint does not list all loans for a member including returned ones";
        Commands.of(service).addSubGoal("d", defect, false, "root");
        Commands.of(service).addSubGoal("r", "The endpoint returns HTTP 404 when the record does not exist", false, "root");

        GoalEntity normalized = service.goalEntity("d");
        assertThat(normalized.getDescription())
                .isEqualTo("GET /loans?memberId={id} endpoint must list all loans for a member including returned ones");
        assertThat(normalized.getMetadata()).containsEntry("normalizedFrom", defect);

        GoalEntity requirement = service.goalEntity("r");
        assertThat(requirement.getDescription())
                .isEqualTo("The endpoint returns HTTP 404 when the record does not exist");
        assertThat(requirement.getMetadata()).doesNotContainKey("normalizedFrom");
    }

    @Test
    void setAcceptanceCriteria_dropsStructuralPlaceholder_keepsRealCriteria() {
        // Run 4 (2026-07-03): the planner-prompted placeholder was persisted as a criterion and,
        // unconfirmable against code by construction, led every T4-BP-3 closure block.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Implement the Foo feature", false, "root");

        Commands.of(service).setAcceptanceCriteria("s", List.of(
                "* (subgoal is structural — no observable output criterion)",
                "POST /foo returns HTTP 201 with the stored entity"));

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("s")).get("acceptanceCriteria"))
                .isEqualTo(List.of("POST /foo returns HTTP 201 with the stored entity"));
    }

    @Test
    void injectCoverageGaps_reopensContradictedTwin_insteadOfInjectingCopy() {
        // Run 7 (2026-07-03): D2 re-detected the same missing endpoint 8×; each injection minted
        // a twin while 4 earlier twins sat falsely COMPLETED. The re-detected gap is deterministic
        // proof the completion is false — the twin reopens, no copy is created.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String gap = "Provide the POST /loans endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("twin", gap, false, "root");
        Commands.of(service).setAcceptanceCriteria("twin", List.of("the endpoint responds"));
        Commands.of(service).saveCriteriaPassStatus("twin", java.util.Map.of(1, true));
        service.goalEntity("twin").setStatus(GoalStatus.COMPLETED);
        long before = service.getAllGoals().size();

        CoverageReviewResult result = service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(gap));

        assertThat(service.getAllGoals()).hasSize((int) before);
        assertThat(service.getGoalById("twin").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.goalEntity("twin").getMetadata()).containsEntry("closureEdgeReopens", 1);
        // The banked pass-map belongs to the contradicted completion: cleared, or T3-BL's
        // all-criteria-banked early exit re-promotes the goal next cycle with zero work
        // (run 9, 2026-07-04: 262 reopens of one goal at ~4/min).
        assertThat(service.getGoalById("twin").getMetadata()).doesNotContainKey("criteriaPassStatus");
        assertThat(result.injected()).containsExactly(gap);
        assertThat(result.injectedIds()).containsExactly("twin");
    }

    @Test
    void injectCoverageGaps_repeatReopen_isNotBrakeObservation() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String gap = "Provide the POST /loans endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("twin", gap, false, "root");
        service.goalEntity("twin").setStatus(GoalStatus.COMPLETED);

        long base = service.countClosureEdgeInjections();
        service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(gap));
        long afterFirst = service.countClosureEdgeInjections();

        // Falsely re-promoted between closure visits — the promote/reopen oscillation.
        service.goalEntity("twin").setStatus(GoalStatus.COMPLETED);
        CoverageReviewResult second = service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(gap));

        assertThat(afterFirst).isEqualTo(base + 1);
        assertThat(service.countClosureEdgeInjections())
                .as("a repeat reopen must not reset the convergence brake")
                .isEqualTo(afterFirst);
        assertThat(service.goalEntity("twin").getMetadata()).containsEntry("closureEdgeReopens", 2);
        assertThat(second.injected()).containsExactly(gap);
    }

    @Test
    void injectCoverageGaps_activeTwin_blocksWithoutDuplicating() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String gap = "Provide the GET /books endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("twin", gap, false, "root");
        long before = service.getAllGoals().size();

        CoverageReviewResult result = service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(gap));

        // Closure still blocks (the gap is real, work is queued) but no copy is created and no
        // brake-progress id is minted for an unchanged tree.
        assertThat(service.getAllGoals()).hasSize((int) before);
        assertThat(result.injected()).containsExactly(gap);
        assertThat(result.injectedIds()).isEmpty();
    }

    /** A GIVEN_UP item a closure gate raised, as the test gate leaves one. */
    private GoalSimilarityService givenUpGateItem(String id, String description) {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal(id, description, false, "root");
        GoalEntity g = service.goalEntity(id);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, com.walpro.autobuilder.run.build.BlockerTypes.GATE_TEST);
        g.setStatus(GoalStatus.GIVEN_UP);
        GoalSimilarityService similarity = mock(GoalSimilarityService.class);
        when(similarity.countGivenUpMatches(anyString())).thenReturn(1L);
        when(similarity.similarity(anyString(), anyString())).thenReturn(0.95f);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "goalSimilarityService", similarity);
        return similarity;
    }

    @Test
    void injectCoverageGaps_gateObservation_reopensItsGivenUpItemUnderTheCurrentObservation() {
        // T4-CQ: two adopted runs dropped the test gate's re-observation 145 and 148 times as a
        // "paraphrase" of its own given-up item, then sat to the deadline with no work.
        givenUpGateItem("suite", "[BUILD_FIX] Make the project's own test suite pass — Tests run: 9, Failures: 4");
        String now = "[BUILD_FIX] Make the project's own test suite pass — Tests run: 14, Errors: 4";
        long before = service.getAllGoals().size();
        long brake = service.countClosureEdgeInjections();

        CoverageReviewResult first = service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(now), true);

        assertThat(service.getAllGoals()).as("reopened, not copied").hasSize((int) before);
        GoalEntity g = service.goalEntity("suite");
        assertThat(g.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(g.getDescription()).as("the model sees what the gate sees NOW").isEqualTo(now);
        assertThat(first.injectedIds()).containsExactly("suite");
        assertThat(service.countClosureEdgeInjections()).isEqualTo(brake + 1);

        g.setStatus(GoalStatus.GIVEN_UP);
        service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(now), true);
        assertThat(g.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.countClosureEdgeInjections())
                .as("a repeat reopen does not reset the convergence brake, which still ends a run that cannot fix it")
                .isEqualTo(brake + 1);
    }

    @Test
    void injectCoverageGaps_aProposalThatIsNotAGateObservationIsStillDroppedAsAParaphrase() {
        givenUpGateItem("suite", "[BUILD_FIX] Make the project's own test suite pass — Tests run: 9, Failures: 4");

        CoverageReviewResult result = service.workItems().injectCoverageGaps(service.goalEntity("root"),
                List.of("[BUILD_FIX] Make the project's own test suite pass — Tests run: 14, Errors: 4"));

        assertThat(result.injected()).isEmpty();
        assertThat(service.getGoalById("suite").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void countUnmetCriteria_aClosureGatesItemEarnsBudgetThoughItsCriterionIsStampedAuthored() {
        // Run 2026-09-24_13-28-12: "exhausted its retry budget (1/0)" -- the test gate's item got
        // one attempt, because its gate-owned criterion is AUTHORED for the closure ledger.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("suite", "[BUILD_FIX] Make the project's own test suite pass", false, "root");
        GoalEntity g = service.goalEntity("suite");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, "acceptanceCriteria", List.of("The project's own automated test suite passes"));
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, "criteriaBinding", java.util.Map.of("1", "AUTHORED"));
        assertThat(service.countUnmetCriteria("suite")).as("an ordinary authored criterion earns nothing").isZero();

        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGINATING_GATE, com.walpro.autobuilder.run.build.BlockerTypes.GATE_TEST);

        assertThat(service.countUnmetCriteria("suite")).isEqualTo(1);
    }

    @Test
    void injectCoverageGaps_freshGap_createsSubgoal() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String gap = "Provide the GET /members/{} endpoint named in the goal specification — no request mapping for it exists in the output.";
        long before = service.getAllGoals().size();

        CoverageReviewResult result = service.workItems().injectCoverageGaps(service.goalEntity("root"), List.of(gap));

        assertThat(service.getAllGoals()).hasSize((int) before + 1);
        assertThat(result.injected()).containsExactly(gap);
        assertThat(result.injectedIds()).hasSize(1);
        assertThat(service.getGoalById(result.injectedIds().get(0)).getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void setAcceptanceCriteria_dropsDiagnosticInstructionTexts() {
        // Run 9 (2026-07-04): stale divergence instructions leaked in as criteria through
        // criteria-copying paths and became the artifact's only closure wall — a diagnostic
        // instruction describes a PAST defect and is unconfirmable once the defect is fixed.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Implement the Foo feature", false, "root");

        Commands.of(service).setAcceptanceCriteria("s", List.of(
                "Diverge — the type 'LoanAlreadyExistsException' is missing but is referenced across 3 subgoals; it dominates this run's compile failures.",
                "[BUILD_FIX] Implement the unconfirmed acceptance criteria against the current code — 2 criteria",
                "Fix compile error in src/main/java/Foo.java: symbol: class Bar",
                "POST /loans returns HTTP 201 with the created loan"));

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("s")).get("acceptanceCriteria"))
                .isEqualTo(List.of("POST /loans returns HTTP 201 with the created loan"));
    }

    @Test
    void applyGoalProgress_fulfilledEndpointWorkItem_refusedWhileEndpointMissing() {
        // Runs 7/9: score-based promotion marked D2 endpoint work items FULFILLED while the
        // endpoint provably had no mapping — the closure gate then contradicted the completion
        // (262-reopen oscillation). Promotion of an endpoint work item now consults the same
        // deterministic query: mapping absent → refuse; mapping present → promote.
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String workItem = "Provide the POST /loans endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("wi", workItem, false, "root");

        String emptyController = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping("/loans")
                public class LoanController {
                    @GetMapping public String list() { return "[]"; }
                }
                """;
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", emptyController)).build());

        GoalProgressApplicationResult refused =
                Progression.of(service).applyGoalProgress("wi", GoalProgressState.FULFILLED);
        assertThat(refused.promoted()).isFalse();
        assertThat(service.getGoalById("wi").getStatus()).isEqualTo(GoalStatus.ACTIVE);

        String withLend = emptyController.replace(
                "@GetMapping public String list() { return \"[]\"; }",
                "@GetMapping public String list() { return \"[]\"; }\n    @PostMapping public String lend() { return \"ok\"; }");
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", withLend)).build());

        Progression.of(service).applyGoalProgress("wi", GoalProgressState.FULFILLED);
        assertThat(service.getGoalById("wi").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_fulfilledEndpointWorkItem_promotesWhenQueryAbstains() {
        // No output on the context — the query has no opinion; promotion must not be blocked
        // on a missing observation (same abstain semantics as the closure edge).
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String workItem = "Provide the POST /loans endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("wi", workItem, false, "root");
        service.setCurrentCycleContext(CycleContextData.builder().build());

        Progression.of(service).applyGoalProgress("wi", GoalProgressState.FULFILLED);

        assertThat(service.getGoalById("wi").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_fulfilled_criterionNamingAbsentEndpoint_refusedAndBankCorrected() {
        // Run 20 (2026-07-07): the criteria checker banked "A request mapping for POST /loans
        // exists" as MET while the D2 structural guard correctly read the same sources as
        // ABSENT — T3-BL re-fired its early exit on the stale bank every cycle for 63 minutes.
        // The FULFILLED application now reconciles the criteria against the structural view:
        // refuse the promotion AND correct the bank so the early exit yields next cycle.
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Provide loan creation in the controller layer", false, "root");
        Commands.of(service).setAcceptanceCriteria("s",
                List.of("A request mapping for POST /loans exists in the application sources"));
        Commands.of(service).saveCriteriaPassStatus("s", java.util.Map.of(1, true)); // the false bank

        String controllerWithoutCreate = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping("/loans")
                public class LoanController {
                    @GetMapping public String list() { return "[]"; }
                }
                """;
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", controllerWithoutCreate)).build());

        GoalProgressApplicationResult refused = Progression.of(service).applyGoalProgress("s", GoalProgressState.FULFILLED);

        assertThat(refused.promoted()).isFalse();
        assertThat(service.getGoalById("s").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getCriteriaPassStatus(service.getGoalById("s")).get(1))
                .as("the structurally-contradicted bank is corrected, not just bypassed")
                .isFalse();
        assertThat(service.allCriteriaDefinedAndBanked("s"))
                .as("T3-BL's early-exit read must now be false — the loop-breaker")
                .isFalse();

        // Once the endpoint lands, the same application promotes normally.
        String controllerWithCreate = controllerWithoutCreate.replace(
                "@GetMapping public String list() { return \"[]\"; }",
                "@GetMapping public String list() { return \"[]\"; }\n    @PostMapping public String lend() { return \"ok\"; }");
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", controllerWithCreate)).build());

        Progression.of(service).applyGoalProgress("s", GoalProgressState.FULFILLED);
        assertThat(service.getGoalById("s").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_fulfilled_negatedEndpointCriterion_abstains() {
        // An absence requirement is satisfied by a missing endpoint — the reconciliation
        // must not read "does not expose DELETE /loans" as a contradicted claim.
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Restrict the loans surface", false, "root");
        Commands.of(service).setAcceptanceCriteria("s", List.of("The API does not expose DELETE /loans"));
        Commands.of(service).saveCriteriaPassStatus("s", java.util.Map.of(1, true));
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/loans")
                        public class LoanController {
                            @GetMapping public String list() { return "[]"; }
                        }
                        """)).build());

        Progression.of(service).applyGoalProgress("s", GoalProgressState.FULFILLED);

        assertThat(service.getGoalById("s").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_fulfilled_endpointCriterion_promotesWhenNoOutputVisible() {
        // No output on the context — the structural query has no opinion; the promotion must
        // not be blocked on a missing observation (same abstain semantics as the closure edge).
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Provide loan creation in the controller layer", false, "root");
        Commands.of(service).setAcceptanceCriteria("s",
                List.of("A request mapping for POST /loans exists in the application sources"));
        Commands.of(service).saveCriteriaPassStatus("s", java.util.Map.of(1, true));
        service.setCurrentCycleContext(CycleContextData.builder().build());

        Progression.of(service).applyGoalProgress("s", GoalProgressState.FULFILLED);

        assertThat(service.getGoalById("s").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void isOpenStructuralRepairLeaf_trueOnlyWhileTheNamedGapIsOpen() {
        // T2-EM's recognition rule: description is a D2 work item AND the demanded endpoint is
        // definitively absent. Built endpoint, non-template description, or no output → false.
        service.setEndpointSurfaceQuery(new com.walpro.autobuilder.structure.EndpointSurfaceQuery());
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        String workItem = "Provide the POST /loans endpoint named in the goal specification — no request mapping for it exists in the output.";
        Commands.of(service).addSubGoal("wi", workItem, false, "root");
        Commands.of(service).addSubGoal("plain", "Implement the loan feature", false, "root");

        String withoutCreate = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping("/loans")
                public class LoanController {
                    @GetMapping public String list() { return "[]"; }
                }
                """;
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", withoutCreate)).build());
        assertThat(service.isOpenStructuralRepairLeaf("wi")).isTrue();
        assertThat(service.isOpenStructuralRepairLeaf("plain")).isFalse();

        String withCreate = withoutCreate.replace(
                "@GetMapping public String list() { return \"[]\"; }",
                "@GetMapping public String list() { return \"[]\"; }\n    @PostMapping public String lend() { return \"ok\"; }");
        service.setCurrentCycleContext(CycleContextData.builder()
                .previousOutput(java.util.Map.of("LoanController.java", withCreate)).build());
        assertThat(service.isOpenStructuralRepairLeaf("wi"))
                .as("gap closed — the exemption ends with it")
                .isFalse();

        service.setCurrentCycleContext(CycleContextData.builder().build());
        assertThat(service.isOpenStructuralRepairLeaf("wi"))
                .as("no output visible — abstain keeps today's suppression")
                .isFalse();
    }

    @Test
    void setAcceptanceCriteria_allPlaceholders_leavesGoalCriteriaLess() {
        // A purely structural subgoal stays criteria-less — its description doubles as the
        // requirement downstream; the sentinel must never become a declared criterion.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("s", "Refactor controller wiring", false, "root");

        Commands.of(service).setAcceptanceCriteria("s", List.of(
                RequirementPhrasingNormalizer.STRUCTURAL_CRITERION_PLACEHOLDER));

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("s"))).doesNotContainKey("acceptanceCriteria");
    }

    @Test
    void countCompletedSubgoalsWithMerges_countsVerifiedCriteriaCompletions_withoutOwnMerge() {
        // T4-I measure extension: rescue-promoted subgoals complete with verified banked
        // criteria but no mergeCount of their own (work landed under siblings) — they are
        // observation-backed convergence progress and must move the brake's count.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("m", "merged work", false, "root");
        service.incrementGoalMergeCount("m");
        Commands.of(service).addSubGoal("v", "verified rescue promotion", false, "root");
        Commands.of(service).setAcceptanceCriteria("v", List.of("c1", "c2"));
        Commands.of(service).saveCriteriaPassStatus("v", java.util.Map.of(1, true, 2, true));
        // Completed but neither merged nor verified — must NOT count.
        Commands.of(service).addSubGoal("n", "bare completion", false, "root");
        // Statuses set last: each new goal is admitted to the journal, which restores the committed statuses.
        for (var id : List.of("m", "v", "n")) service.goalEntity(id).setStatus(GoalStatus.COMPLETED);

        assertThat(service.countCompletedSubgoalsWithMerges()).isEqualTo(2);
    }

    @Test
    void rescopeResidueSubGoal_createsFollowUpWithUnmetCriteria_andSubsumesOriginal() {
        // T4-BP-4: partial verification at the give-up edge — unmet criteria become one
        // focused follow-up; the exhausted goal passes the closure ledger as SUBSUMED.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Validate book and member before loan creation", true, "root");
        Commands.of(service).setAcceptanceCriteria("x", List.of("helpers exist", "404 when book or member missing"));

        var residueId = com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("x", List.of("404 when book or member missing"));

        assertThat(residueId).isPresent();
        GoalEntity original = service.goalEntity("x");
        assertThat(original.getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        GoalEntity residue = service.goalEntity(residueId.get());
        assertThat(residue.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(residue.getRole()).isEqualTo(GoalProgression.VERIFICATION_RESIDUE_ROLE);
        assertThat(residue.getParentId()).isEqualTo("root");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(residue).get("acceptanceCriteria"))
                .isEqualTo(List.of("404 when book or member missing"));
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo(residueId.get());
    }

    @Test
    void rescopeResidueSubGoal_oneGenerationOnly_residueGoalsAreNotRescoped() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Validate input shapes", true, "root");
        Commands.of(service).setAcceptanceCriteria("x", List.of("a", "b"));

        var gen1 = com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("x", List.of("b"));
        assertThat(gen1).isPresent();

        var gen2 = com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal(gen1.get(), List.of("b"));
        assertThat(gen2).isEmpty();
        assertThat(service.getGoalById(gen1.get()).getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void rescopeResidueSubGoal_emptyUnmetOrUnknownGoal_noOp() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Some work", true, "root");

        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("x", List.of())).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("nope", List.of("c"))).isEmpty();
        assertThat(service.getGoalById("x").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void divideExhaustedSubGoal_createsPerCriterionChildren_inheritsRequiredOrigin_andSubsumesOriginal() {
        // T2-EJ: a 0-pass exhausted subgoal with multiple unmet criteria is divided into
        // per-criterion subgoals. The children must inherit the REQUIRED origin — addSubGoal's
        // own rule would stamp the injected role as EXTRA and the slice-1a closure would absorb
        // their failures, falsely completing the root.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Implement the loan creation endpoint", true, "root");
        Commands.of(service).setAcceptanceCriteria("x", List.of(
                "404 when book or member missing", "409 when book already on loan", "422 when member has too many active loans"));

        List<String> childIds = com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of(
                "404 when book or member missing", "409 when book already on loan", "422 when member has too many active loans"));

        assertThat(childIds).hasSize(3);
        assertThat(service.getGoalById("x").getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        GoalEntity first = service.goalEntity(childIds.get(0));
        assertThat(first.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(first.getRole()).isEqualTo(GoalProgression.DIVIDED_CRITERION_ROLE);
        assertThat(first.getParentId()).isEqualTo("root");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(first).get("acceptanceCriteria"))
                .isEqualTo(List.of("404 when book or member missing"));
        for (String id : childIds) {
            assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.goalEntity(id)))
                    .containsEntry(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.ORIGIN, "required");
        }
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo(childIds.get(0));
    }

    @Test
    void divideExhaustedSubGoal_oneDivisionLevelOnly_dividedAndResidueGoalsAreNotDivided() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Implement the loan endpoints", true, "root");
        Commands.of(service).setAcceptanceCriteria("x", List.of("a", "b"));

        List<String> gen1 = com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of("a", "b"));
        assertThat(gen1).hasSize(2);
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal(gen1.get(0), List.of("a1", "a2"))).isEmpty();
        assertThat(service.getGoalById(gen1.get(0)).getStatus()).isEqualTo(GoalStatus.ACTIVE);

        Commands.of(service).addSubGoal("y", "Validate input shapes", true, "root");
        Commands.of(service).setAcceptanceCriteria("y", List.of("c", "d"));
        var residue = com.walpro.autobuilder.testsupport.Progression.of(service).rescopeResidueSubGoal("y", List.of("c", "d"));
        assertThat(residue).isPresent();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal(residue.get(), List.of("c", "d"))).isEmpty();
    }

    @Test
    void divideExhaustedSubGoal_fewerThanTwoDistinctCriteria_noOp() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Some work", true, "root");

        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of())).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of("only one"))).isEmpty();
        // Two entries that dedupe to one distinct criterion — nothing to split.
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of("same", " same "))).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("nope", List.of("a", "b"))).isEmpty();
        assertThat(service.getGoalById("x").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void divideExhaustedSubGoal_allChildrenFilteredByGivenUpDedup_noOp() {
        // T1-DE dedup: a child description matching an already-GIVEN_UP goal is not re-proposed;
        // when every child is filtered, the caller proceeds with the normal give-up.
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("x", "Some work", true, "root");
        GoalSimilarityService similarity = mock(GoalSimilarityService.class);
        when(similarity.countGivenUpMatches(anyString()))
                .thenReturn((long) GoalSimilarityService.GIVEN_UP_RETRY_LIMIT);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "goalSimilarityService", similarity);

        assertThat(com.walpro.autobuilder.testsupport.Progression.of(service).divideExhaustedSubGoal("x", List.of("a", "b"))).isEmpty();
        assertThat(service.getGoalById("x").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void testDeepGoalTreeAndSubgoalPromotion() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        Commands.of(service).addSubGoal("a", "Step A", true, "root");
        Commands.of(service).addSubGoal("b", "Step B", true, "a");
        Commands.of(service).addSubGoal("c", "Step C", true, "b");
        seedCriteriaPassed("a", "b", "c");

        assertEquals("c", service.getCurrentSubGoal().getId());

        // Promote repeatedly
        Progression.of(service).promoteCurrentSubGoal(); // c -> completed
        assertEquals("b", service.getCurrentSubGoal().getId());

        Progression.of(service).promoteCurrentSubGoal(); // b -> completed
        assertEquals("a", service.getCurrentSubGoal().getId());

        Progression.of(service).promoteCurrentSubGoal(); // a -> completed
        assertNull(service.getCurrentSubGoal());

        assertEquals(GoalStatus.COMPLETED, service.getRootGoal().getStatus());
    }

    @Test
    void promoteCurrentSubGoal_T1DH_branchExhaustedAboveRatio_skipsPlannerAndCompletesRoot() {
        // T1-DH: when promoting the last active subgoal would otherwise trigger a re-plan against
        // root, the pre-plan autoComplete check fires first. With ratio 1/1 = 1.0 > 0.5 the root
        // is marked COMPLETED and the planner callback is NOT invoked — preventing the cycle-7
        // duplicate-injection waste described in the T1-DH ticket.
        PlanningCallback mockCallback = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(mockCallback);

        Commands.of(service).resetInitialGoal("root", "Milestone");
        Commands.of(service).addSubGoal("g1", "Single Goal", true, "root");
        seedCriteriaPassed("g1");
        assertEquals("g1", service.getCurrentSubGoal().getId());

        boolean success = Progression.of(service).promoteCurrentSubGoal();

        assertTrue(success);
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());

        // A second promote on a now-completed root is a no-op; the planner still must not fire.
        Progression.of(service).promoteCurrentSubGoal();
        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());
    }

    @Test
    void testStructureWithMultipleBranches() {
        Commands.of(service).resetInitialGoal("root", "Root Goal");

        Commands.of(service).addSubGoal("a", "Branch A", false, "root");
        Commands.of(service).addSubGoal("b", "Branch B", true, "root"); // Set as current
        Commands.of(service).addSubGoal("b1", "Sub B.1", true, "b");
        Commands.of(service).addSubGoal("b2", "Sub B.2", true, "b1");

        // Should promote back up through B.2 → B.1 → B → then continue to A
        assertEquals("b2", service.getCurrentSubGoal().getId());
        Progression.of(service).promoteCurrentSubGoal();
        assertEquals("b1", service.getCurrentSubGoal().getId());
        Progression.of(service).promoteCurrentSubGoal();
        assertEquals("b", service.getCurrentSubGoal().getId());
        Progression.of(service).promoteCurrentSubGoal();
        assertEquals("a", service.getCurrentSubGoal().getId());
    }

    @Test
    void testMigrateToGraphWritesGoals() {
        Commands.of(service).resetInitialGoal("root", "Main Goal"); // 2 saves
        Commands.of(service).addSubGoal("a", "A", true); // 2 saves
        Commands.of(service).addSubGoal("b", "B under A", true, "a"); // 2 saves
        Commands.of(service).addSubGoal("c", "C under B", true, "b"); // 2 saves

        com.walpro.autobuilder.testsupport.TreeSync.of(service).migrateToGraph(); // 4 saves

        verify(goalGraphService, atLeast(4)).save(any(GoalEntity.class));
        verify(goalGraphService, atLeast(1)).setParent(eq("a"), eq("root"));
        verify(goalGraphService, atLeast(1)).setParent(eq("b"), eq("a"));
        verify(goalGraphService, atLeast(1)).setParent(eq("c"), eq("b"));
        verify(goalGraphService, atLeastOnce()).setState(eq("root"), any());
    }

    @Test
    void testPruneShouldRemoveCompletedOrGivenUpBranches() {
        Commands.of(service).resetInitialGoal("root", "Goal");

        Commands.of(service).addSubGoal("g1", "G1", true, "root");
        Commands.of(service).addSubGoal("g2", "G2", true, "g1");
        Commands.of(service).addSubGoal("g3", "G3", true, "g2");

        // Mark all as completed
        Progression.of(service).markGoalCompleted("g3");
        Progression.of(service).markGoalCompleted("g2");
        Progression.of(service).markGoalCompleted("g1");

        // Trigger pruning
        service.pruneCompletedBranches();

        GoalEntity root = service.rootGoalEntity();
        List<GoalEntity> remaining = root.getSubGoals();
        assertTrue(remaining.isEmpty(), "Expected all pruned goals to be removed from tree.");
        assertNull(service.getGoalById("g1"));
        assertNull(service.getGoalById("g2"));
        assertNull(service.getGoalById("g3"));
    }

    @Test
    void promoteCurrentSubGoal_T1DH_repeatedPromoteOnExhaustedRoot_doesNotInvokePlanner() {
        // T1-DH supersedes the older plannedOnce-based throttle: once the last subgoal has been
        // promoted under root, autoComplete marks root terminal and any number of follow-up
        // promote calls leave the planner uninvoked.
        PlanningCallback mockCallback = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(mockCallback);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only leaf", true, "root");
        seedCriteriaPassed("g1");
        assertEquals("g1", service.getCurrentSubGoal().getId());

        Progression.of(service).promoteCurrentSubGoal();
        assertNull(service.getCurrentSubGoal());
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);

        Progression.of(service).promoteCurrentSubGoal();
        Progression.of(service).promoteCurrentSubGoal();

        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());
    }

    @Test
    void promoteCurrentSubGoal_T1DH_plannerCallbackNotInvoked_whenRootAutoCompletesFirst() {
        // T1-DH: with a single completed child under root, the pre-plan autoComplete check marks
        // root COMPLETED before any planInto call can fire. The callback must therefore never see
        // the cycle context, even when promotion is invoked twice.
        PlanningCallback mockCallback = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(mockCallback);

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("fb").build();
        service.setCurrentCycleContext(ctx);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only leaf", true, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).promoteCurrentSubGoal();

        assertNull(service.getCurrentSubGoal());
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);

        Progression.of(service).promoteCurrentSubGoal();

        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());
    }

    @Test
    void promoteCurrentSubGoal_T1DH_plannerCallbackNotInvoked_evenWhenWillingToAddNewLeaf() {
        // T1-DH: a callback that would otherwise inject new leaves under root must not be reached
        // when the first wave is already satisfied. After promotion, root is COMPLETED and the
        // currentSubGoalId stays null — no spurious second-wave subgoals are added.
        PlanningCallback callback = (ctx, parentId) -> {
            Commands.of(service).addSubGoal("n1", "New 1", true, parentId);
            Commands.of(service).addSubGoal("n2", "New 2", false, parentId);
            return 2;
        };
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(callback);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only leaf", true, "root");
        seedCriteriaPassed("g1");

        Progression.of(service).promoteCurrentSubGoal();

        assertNull(service.getCurrentSubGoal());
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertNull(service.getGoalById("n1"));
        assertNull(service.getGoalById("n2"));
    }

    @Test
    void promoteCurrentSubGoal_whenPlannerAddsNoNewLeaf_resultsInExhaustedPointer() {
        PlanningCallback callback = (ctx, parentId) -> {
            // intentionally inject nothing
            return 0;
        };
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(callback);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only leaf", true, "root");

        Progression.of(service).promoteCurrentSubGoal();

        assertNull(service.getCurrentSubGoal());
    }

    @Test
    void promoteCurrentSubGoal_T1DH_supersedesT1BKDedupZeroPath_byPreemptingPlannerEntirely() {
        // T1-BK previously handled the "planner called → 0 injected (all deduped)" path by
        // skipping autoComplete and raising REPLAN_REQUESTED. T1-DH supersedes that path for the
        // single-child-completed configuration: autoComplete fires BEFORE planInto, so the
        // planInto-injects-zero scenario is now structurally unreachable from this entrypoint and
        // the root is marked COMPLETED instead of being held ACTIVE under REPLAN_REQUESTED.
        PlanningCallback callback = (ctx, parentId) -> 0;
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(callback);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only leaf", true, "root");
        seedCriteriaPassed("g1");

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).promoteCurrentSubGoal();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.getCurrentCycleContext().hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isFalse();
    }

    @Test
    void autoCompleteRootIfSatisfied_T1BZ_majorityGivenUp_marksRootGivenUpAndRaisesGoalExhausted() {
        // T1-BZ: when the majority of direct children are GIVEN_UP, root must be marked GIVEN_UP
        // and GOAL_EXHAUSTED must be raised on currentCycleContext (not COMPLETED).
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Child one valid text", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid text", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid text", false, "root");
        Commands.of(service).addSubGoal("g4", "Child four valid text", false, "root");
        Commands.of(service).addSubGoal("g5", "Child five valid text", false, "root");
        Commands.of(service).addSubGoal("g6", "Child six valid text", false, "root");
        // 4 GIVEN_UP, 2 COMPLETED → ratio = 2/6 ≈ 0.33 ≤ 0.5 threshold → GIVEN_UP
        Progression.of(service).markGoalGivenUp("g1");
        Progression.of(service).markGoalGivenUp("g2");
        Progression.of(service).markGoalGivenUp("g3");
        Progression.of(service).markGoalGivenUp("g4");
        Progression.of(service).markGoalCompleted("g5");
        Progression.of(service).markGoalCompleted("g6");

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getCurrentCycleContext()).isNotNull();
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isTrue();
    }

    @Test
    void autoCompleteRootIfSatisfied_T2DR_allCompletedAndSubsumed_marksRootCompleted() {
        // T2-DR: 4 COMPLETED with banked criteria + 1 SUBSUMED. The observation-ledger closure
        // rule accepts both states and marks root COMPLETED.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Child one valid text", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid text", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid text", false, "root");
        Commands.of(service).addSubGoal("g4", "Child four valid text", false, "root");
        Commands.of(service).addSubGoal("g5", "Child five valid text", false, "root");
        seedCriteriaPassed("g1", "g2", "g3", "g4", "g5");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("g2");
        Progression.of(service).markGoalCompleted("g3");
        Progression.of(service).markGoalCompleted("g4");
        Progression.of(service).transitionGoal("g5", GoalStatus.SUBSUMED, "covered by its siblings");
        assertThat(service.getGoalById("g5").getStatus()).isEqualTo(GoalStatus.SUBSUMED);

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isFalse();
    }

    @Test
    void autoCompleteRootIfSatisfied_deferredWhileReplanInFlight() {
        // Replan atomicity: the planner prunes before it injects; the transiently empty
        // active set must not complete the root mid-replan (2026-06-08 23:53:26 false positive).
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only child valid text", false, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).markGoalCompleted("g1");

        Progression.of(service).beginPlanning();
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);

        Progression.of(service).endPlanning();
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void markGoalGivenUp_T4AJ_semanticAdoptiveParent_winsOverAncestor() {
        // T4-AJ Part A: a merge-bearing child of a dying parent is re-parented to the
        // reviewer's semantic match, not the structural nearest-ACTIVE-ancestor.
        var adoption = mock(GoalAdoptionService.class);
        service.setGoalAdoptionService(adoption);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("dying-parent", "Old loans branch valid text", false, "root");
        Commands.of(service).addSubGoal("orphan", "Implement LoanService validation valid text", false, "dying-parent");
        Commands.of(service).addSubGoal("semantic-target", "Loan service business logic valid text", false, "root");
        service.goalEntity("orphan").getMetadata().put(GoalWorkingState.MERGES, 1);

        when(adoption.findAdoptiveParent(argThat(g -> g != null && g.getId().equals("orphan")), anyList()))
                .thenReturn(java.util.Optional.of(service.goalEntity("semantic-target")));

        Progression.of(service).markGoalGivenUp("dying-parent");

        GoalEntity orphan = service.goalEntity("orphan");
        assertThat(orphan.getParentId()).isEqualTo("semantic-target");
        assertThat(orphan.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(orphan.getMetadata().get("adoptionSource")).isEqualTo("semantic-reviewer");
    }

    @Test
    void markGoalGivenUp_T4AJ_reviewerEmpty_fallsBackToStructuralAncestor() {
        var adoption = mock(GoalAdoptionService.class);
        when(adoption.findAdoptiveParent(any(), anyList())).thenReturn(java.util.Optional.empty());
        service.setGoalAdoptionService(adoption);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("dying-parent", "Old loans branch valid text", false, "root");
        Commands.of(service).addSubGoal("orphan", "Implement LoanService validation valid text", false, "dying-parent");
        service.goalEntity("orphan").getMetadata().put(GoalWorkingState.MERGES, 1);

        Progression.of(service).markGoalGivenUp("dying-parent");

        GoalEntity orphan = service.goalEntity("orphan");
        assertThat(orphan.getParentId()).isEqualTo("root");
        assertThat(orphan.getMetadata().get("adoptionSource")).isEqualTo("structural-ancestor");
    }

    @Test
    void peekCurrentSubGoal_isReadOnly_neverDelegatesToClosure() {
        // T1-FD slice 1: a UI tree refresh reached autoCompleteRootIfSatisfied (and its
        // coverage-reviewer LLM call) through getCurrentSubGoal's T1-CN delegation when the
        // tree was all-terminal — on http-nio threads, past the system pause, livelocking
        // the local model (2026-07-02 run 4). Observers peek; only the loop recovers/closes.
        var coverage = mock(com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService.class);
        service.setCoverageRetrospectiveService(coverage);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only child valid text", true, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).markGoalCompleted("g1");
        // All children terminal, pointer cleared — exactly run 4's end state.
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, null);

        assertThat(service.peekCurrentSubGoal()).isNull();
        assertThat(service.getRootGoal().getStatus()).isNotEqualTo(GoalStatus.COMPLETED);
        verifyNoInteractions(coverage);

        // A live pointer is returned as-is.
        Commands.of(service).addSubGoal("g2", "Second child valid text", true, "root");
        assertThat(service.peekCurrentSubGoal().getId()).isEqualTo("g2");
        verifyNoInteractions(coverage);
    }

    @Test
    void autoCompleteRootIfSatisfied_completesWithoutACoverageReview() {
        // The completion edge never consults the coverage retrospective (the T2-EG gate that did was
        // deleted by T5-BL 2026-09-24). T4-BP-3 is the single home for "is the work done?"; with no
        // verifier wired and all subgoals closed, the root completes without the extra LLM call.
        var coverage = mock(com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService.class);
        service.setCoverageRetrospectiveService(coverage);

        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Only child valid text", false, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).markGoalCompleted("g1");

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        verify(coverage, never()).reviewMissingFeatures(anyString(), anyList());
    }

    @Test
    void sanitizeProposedSubGoals_dedupesWithinBatch_afterNormalization() {
        List<String> out = Commands.of(service).sanitizeProposedSubGoals(List.of(
                "  Add unit tests for /hello endpoint   ",
                "Add   unit   tests for /hello endpoint",
                "ADD UNIT TESTS FOR /HELLO ENDPOINT", // NOTE: your normalizeGoalText does not lowercase result,
                // so this will remain distinct unless you later add case-folding.
                "as an AI I will do X",               // should be dropped
                "fix",                                // dropped
                "improve",                            // dropped
                "short"                               // dropped (min chars)
        ));

        // With current implementation: exact de-dup only, not case-insensitive.
        // So we expect 2 entries (first two collapse, ALLCAPS stays).
        assertThat(out).containsExactly(
                "Add unit tests for /hello endpoint",
                "ADD UNIT TESTS FOR /HELLO ENDPOINT"
        );
    }

    @Test
    void sanitizeProposedSubGoals_enforcesMaxNewSubGoals_afterFiltering() {
        List<String> raw = List.of(
                "Short",                      // filtered (min chars)
                "as an ai blah blah",         // filtered
                "Refactor",                   // filtered (refactor)
                "Subgoal 01 valid text",
                "Subgoal 02 valid text",
                "Subgoal 03 valid text",
                "Subgoal 04 valid text",
                "Subgoal 05 valid text",
                "Subgoal 06 valid text",
                "Subgoal 07 valid text",
                "Subgoal 08 valid text",
                "Subgoal 09 valid text",
                "Subgoal 10 valid text"
        );

        List<String> out = Commands.of(service).sanitizeProposedSubGoals(raw);

        // DEFAULT_MAX_NEW_SUBGOALS is 8
        assertThat(out).hasSize(8);
        assertThat(out.get(0)).isEqualTo("Subgoal 01 valid text");
        assertThat(out.get(7)).isEqualTo("Subgoal 08 valid text");
    }

    @Test
    void addSubGoalsBatch_addsOnlySanitized_andSetsOnlyFirstAsCurrent() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        // Create a container subgoal (parent) under root so we can add children to it.
        Commands.of(service).addSubGoal("goal-parent", "Container subgoal for planning", true, "root");

        List<String> created = Commands.of(service).addSubGoalsBatch(
                List.of(
                        "  First valid planned subgoal  ",
                        "Second valid planned subgoal",
                        "fix",   // filtered
                        "short"  // filtered
                ),
                "goal-parent",
                true,           // setFirstAsCurrent
                "planner",
                null
        );

        assertThat(created).hasSize(2);

        // The first created one should be current (setFirstAsCurrent)
        GoalEntity current = service.currentSubGoalEntity();
        assertThat(current).isNotNull();
        assertThat(created.get(0)).isEqualTo(current.getId());

        // Both children should exist and be ACTIVE SUBGOALs under goal-parent
        List<GoalEntity> children = service.subGoalEntities("goal-parent");
        assertThat(children).hasSize(2);
        assertThat(children.get(0).getDescription()).isEqualTo("First valid planned subgoal");
        assertThat(children.get(1).getDescription()).isEqualTo("Second valid planned subgoal");
    }

    @Test
    void promoteCurrentSubGoal_marksPlannedOnceAndDoesNotReplanAgain_forSameParent() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        // Build: root -> parent -> leaf
        Commands.of(service).addSubGoal("goal-parent", "Parent container for branch", false, "root");
        Commands.of(service).addSubGoal("goal-leaf", "Leaf actionable subgoal", true, "goal-parent");

        // Simulate: leaf is completed, no active siblings remain -> shouldTriggerPlanner would consider replanning
        // We want to ensure: if plannedOnce is set, it should NOT call planningCallback.
        PlanningCallback cb = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(cb);

        // Mark parent as already planned once
        com.walpro.autobuilder.testsupport.Commands.of(service).markPlannedOnce("goal-parent");

        // Promote leaf
        boolean promoted = Progression.of(service).promoteCurrentSubGoal();

        assertThat(promoted).isTrue();

        // plannedOnce should prevent replanning callback
        verify(cb, never()).planInto(any(), eq("goal-parent"));

        // leaf becomes COMPLETED, and currentSubGoalId should advance (may become parent or null depending on tree)
        assertThat(service.getGoalById("goal-leaf").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_whenFulfilledForCurrent_promotes_andReturnsActuallyPromotedTrue() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        // Arrange: root -> leaf1 (current) and leaf2 (sibling)
        Commands.of(service).addSubGoal("goal-leaf-1", "First leaf subgoal to complete", true, "root");
        Commands.of(service).addSubGoal("goal-leaf-2", "Second leaf subgoal to become current", false, "root");

        String before = service.getCurrentSubGoal().getId();
        assertThat(before).isEqualTo("goal-leaf-1");

        // Act
        GoalProgressApplicationResult r = Progression.of(service).applyGoalProgress("goal-leaf-1", GoalProgressState.FULFILLED);

        // Assert: leaf1 completed
        assertThat(service.getGoalById("goal-leaf-1").getStatus()).isEqualTo(GoalStatus.COMPLETED);

        // Assert: current moved to leaf2 (or at least changed away from leaf1)
        String after = service.getCurrentSubGoal() != null ? service.getCurrentSubGoal().getId() : null;
        assertThat(after).isNotEqualTo(before);
        assertThat(after).isEqualTo("goal-leaf-2");

        // Assert result contract
        assertThat(r.goalId()).isEqualTo("goal-leaf-1");
        assertThat(r.previousSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r.newSubGoalId()).isEqualTo("goal-leaf-2");

        // “adopted/promoted means subgoal changed”
        assertThat(r.promoted()).isTrue();

        // root should not auto-complete here (since leaf2 still active)
        assertThat(r.rootAutoCompleted()).isFalse();
    }

    @Test
    void applyGoalProgress_whenFulfilledForNonCurrent_marksCompleted_butDoesNotPromote() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        // Arrange: root -> leaf1 (current) and leaf2 (non-current sibling)
        Commands.of(service).addSubGoal("goal-leaf-1", "First leaf subgoal to remain current", true, "root");
        Commands.of(service).addSubGoal("goal-leaf-2", "Second leaf subgoal to be fulfilled non-current", false, "root");

        String beforeCurrent = service.getCurrentSubGoal().getId();
        assertThat(beforeCurrent).isEqualTo("goal-leaf-1");

        // Act: fulfill the non-current goal
        GoalProgressApplicationResult r = Progression.of(service).applyGoalProgress("goal-leaf-2", GoalProgressState.FULFILLED);

        // Assert: non-current goal is completed
        assertThat(service.getGoalById("goal-leaf-2").getStatus()).isEqualTo(GoalStatus.COMPLETED);

        // Assert: current pointer did NOT change
        String afterCurrent = service.getCurrentSubGoal() != null ? service.getCurrentSubGoal().getId() : null;
        assertThat(afterCurrent).isEqualTo("goal-leaf-1");

        // Result contract: not promoted, pointer stable
        assertThat(r.goalId()).isEqualTo("goal-leaf-2");
        assertThat(r.promoted()).isFalse();
        assertThat(r.previousSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r.newSubGoalId()).isEqualTo("goal-leaf-1");

        // Root should not auto-complete here because leaf1 is still active
        assertThat(r.rootAutoCompleted()).isFalse();
    }

    @Test
    void applyGoalProgress_whenCalledWithNullArgs_returnsNotPromoted_andKeepsPointer() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        Commands.of(service).addSubGoal("goal-leaf-1", "First leaf subgoal to remain current", true, "root");
        String beforeCurrent = service.getCurrentSubGoal().getId();
        assertThat(beforeCurrent).isEqualTo("goal-leaf-1");

        // Act: null progress
        GoalProgressApplicationResult r1 = Progression.of(service).applyGoalProgress("goal-leaf-1", null);

        // Assert: pointer unchanged, no promotion
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("goal-leaf-1");
        assertThat(r1.promoted()).isFalse();
        assertThat(r1.previousSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r1.newSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r1.rootAutoCompleted()).isFalse();

        // Act: null goalId
        GoalProgressApplicationResult r2 = Progression.of(service).applyGoalProgress(null, GoalProgressState.FULFILLED);

        // Assert: pointer unchanged, no promotion
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("goal-leaf-1");
        assertThat(r2.promoted()).isFalse();
        assertThat(r2.previousSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r2.newSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r2.rootAutoCompleted()).isFalse();
    }

    @Test
    void applyGoalProgress_whenGivenUpForCurrent_advancesCurrentSubGoalToNextSibling() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        Commands.of(service).addSubGoal("goal-leaf-1", "First leaf — will be given up", true, "root");
        Commands.of(service).addSubGoal("goal-leaf-2", "Second leaf — should become current", false, "root");

        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("goal-leaf-1");

        GoalProgressApplicationResult r = Progression.of(service).applyGoalProgress("goal-leaf-1", GoalProgressState.GIVEN_UP);

        // given-up goal is marked GIVEN_UP
        assertThat(service.getGoalById("goal-leaf-1").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);

        // current pointer advances to the sibling — not stuck on the given-up goal
        GoalEntity current = service.currentSubGoalEntity();
        assertThat(current).isNotNull();
        assertThat(current.getId()).isEqualTo("goal-leaf-2");
        assertThat(current.getStatus()).isEqualTo(GoalStatus.ACTIVE);

        assertThat(r.previousSubGoalId()).isEqualTo("goal-leaf-1");
        assertThat(r.newSubGoalId()).isEqualTo("goal-leaf-2");
    }

    @Test
    void applyGoalProgress_whenGivenUpForNonCurrent_doesNotMoveCurrentSubGoal() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");

        Commands.of(service).addSubGoal("goal-leaf-1", "First leaf — current", true, "root");
        Commands.of(service).addSubGoal("goal-leaf-2", "Second leaf — will be given up", false, "root");

        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("goal-leaf-1");

        Progression.of(service).applyGoalProgress("goal-leaf-2", GoalProgressState.GIVEN_UP);

        assertThat(service.getGoalById("goal-leaf-2").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        // current pointer must not change
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("goal-leaf-1");
    }

    @Test
    void completedGoal_cannotBeReactivatedBySetCurrentSubGoal() {
        Commands.of(service).resetInitialGoal("root", "Main Goal");
        Commands.of(service).addSubGoal("goal-leaf-1", "Leaf 1", true, "root");

        Progression.of(service).markGoalCompleted("goal-leaf-1");

        assertThat(service.getGoalById("goal-leaf-1").getStatus()).isEqualTo(GoalStatus.COMPLETED);

        Throwable thrown = catchThrowable(() -> com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("goal-leaf-1"));

        assertThat(thrown).isNotNull();
        assertThat(service.getGoalById("goal-leaf-1").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    // --- T2-AL: per-parent exhaustion ---

    @Test
    void exhaustParentIfStuck_belowFloorAndBelowMajority_doesNothing() {
        // 2 children, 1 GIVEN_UP: floor=3 not reached, majority (ceil(2*0.51)=2) not reached either
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child 1", true, "parent");
        Commands.of(service).addSubGoal("c2", "Child 2", false, "parent");

        Progression.of(service).applyGoalProgress("c1", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("c1", 3);

        assertThat(result).isFalse();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void exhaustParentIfStuck_strictMajorityGivenUpWithNoCompletions_marksParentGivenUp() {
        // 3 children, 3 GIVEN_UP: floor=3 reached, majority (ceil(3*0.51)=2) exceeded
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child 1", true, "parent");
        Commands.of(service).addSubGoal("c2", "Child 2", false, "parent");
        Commands.of(service).addSubGoal("c3", "Child 3", false, "parent");

        Progression.of(service).applyGoalProgress("c1", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c2", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c3", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("c3", 3);

        assertThat(result).isTrue();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void exhaustParentIfStuck_majorityRuleOverridesFloor_largeFamilyFiresLater() {
        // 10 children: floor=3 would fire at 3, but majority rule requires ceil(10*0.51)=6
        // 5 GIVEN_UP → below majority → should NOT fire
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        for (int i = 1; i <= 10; i++) {
            Commands.of(service).addSubGoal("c" + i, "Child " + i, i == 1, "parent");
        }
        for (int i = 1; i <= 5; i++) {
            Progression.of(service).applyGoalProgress("c" + i, GoalProgressState.GIVEN_UP);
        }

        boolean result = Progression.of(service).exhaustParentIfStuck("c5", 3);

        assertThat(result).isFalse();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void exhaustParentIfStuck_majorityRuleOverridesFloor_largeFamilyFiresAtMajority() {
        // 10 children: majority threshold = ceil(10*0.51) = 6
        // 6 GIVEN_UP → fires
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        for (int i = 1; i <= 10; i++) {
            Commands.of(service).addSubGoal("c" + i, "Child " + i, i == 1, "parent");
        }
        for (int i = 1; i <= 6; i++) {
            Progression.of(service).applyGoalProgress("c" + i, GoalProgressState.GIVEN_UP);
        }

        boolean result = Progression.of(service).exhaustParentIfStuck("c6", 3);

        assertThat(result).isTrue();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void exhaustParentIfStuck_withCompletedChild_doesNotExhaustParent() {
        // c1 completes (merge happened), c2 and c3 give up — completions block exhaustion
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child 1", true, "parent");
        Commands.of(service).addSubGoal("c2", "Child 2", false, "parent");
        Commands.of(service).addSubGoal("c3", "Child 3", false, "parent");

        Progression.of(service).applyGoalProgress("c1", GoalProgressState.FULFILLED);
        Progression.of(service).applyGoalProgress("c2", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c3", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("c3", 2);

        assertThat(result).isFalse();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void exhaustParentIfStuck_skipsRootParent() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("c1", "Child 1", true, "root");
        Commands.of(service).addSubGoal("c2", "Child 2", false, "root");
        Commands.of(service).addSubGoal("c3", "Child 3", false, "root");

        Progression.of(service).applyGoalProgress("c1", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c2", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c3", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("c3", 3);

        assertThat(result).isFalse();
        assertThat(service.getGoalById("root").getStatus()).isNotEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void exhaustParentIfStuck_cascadesRemainingActiveChildren() {
        // 4 children, 3 GIVEN_UP (majority reached), c4 still ACTIVE → must be cascaded
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child 1", true, "parent");
        Commands.of(service).addSubGoal("c2", "Child 2", false, "parent");
        Commands.of(service).addSubGoal("c3", "Child 3", false, "parent");
        Commands.of(service).addSubGoal("c4", "Child 4", false, "parent");

        Progression.of(service).applyGoalProgress("c1", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c2", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("c3", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("c3", 3);

        assertThat(result).isTrue();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("c4").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void markGoalGivenUp_cascade_marksAllActiveChildrenGivenUp() {
        // T1-CA: ACTIVE children with no merged work are cascaded GIVEN_UP when the parent is given up.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child one", false, "parent");
        Commands.of(service).addSubGoal("c2", "Child two", false, "parent");

        Progression.of(service).markGoalGivenUp("parent");

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("c1").getStatus()).isEqualTo(GoalStatus.GIVEN_UP); // cascaded
        assertThat(service.getGoalById("c2").getStatus()).isEqualTo(GoalStatus.GIVEN_UP); // cascaded
    }

    @Test
    void markGoalGivenUp_cascade_marksEntireSubtreeGivenUp() {
        // T1-CA: entire merge-less subtree (including grandchildren) is cascaded.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child of parent", false, "parent");
        Commands.of(service).addSubGoal("grandchild", "Grandchild of c1", false, "c1");

        Progression.of(service).markGoalGivenUp("parent");

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("c1").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("grandchild").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void markGoalGivenUp_T1EJ_protectsMergeBearingChildFromCascade() {
        // T1-EJ: cascade must skip merge-bearing descendants. C1 (mergeCount=0) is cascaded
        // GIVEN_UP; C2 (mergeCount=1) carries real merged work and stays ACTIVE.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child without merge", false, "parent");
        Commands.of(service).addSubGoal("c2", "Child with merge", false, "parent");

        service.incrementGoalMergeCount("c2");

        Progression.of(service).markGoalGivenUp("parent");

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("c1").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(service.getGoalById("c2").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void markGoalGivenUp_cascade_childrenOfGivenUpParentNotReturnedByGetRemainingGoals() {
        // T1-CA: orphaned children must not appear in getRemainingGoals() after parent is given up
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", false, "root");
        Commands.of(service).addSubGoal("c1", "Child one", false, "parent");
        Commands.of(service).addSubGoal("c2", "Child two", false, "parent");
        Commands.of(service).addSubGoal("grandchild", "Grandchild", false, "c1");

        Progression.of(service).markGoalGivenUp("parent");

        List<GoalEntity> remaining = service.remainingGoalEntities();
        assertThat(remaining).extracting(GoalEntity::getId)
                .doesNotContain("parent", "c1", "c2", "grandchild");
    }

    // --- T1-CB: getCurrentSubGoal does not clobber GIVEN_UP root to COMPLETED ---

    @Test
    void getCurrentSubGoal_T1CB_whenRootGivenUpAndCurrentSubGoalIdNull_doesNotClobberToCompleted() {
        // Reproduces the bug where T1-BZ marks root GIVEN_UP, then getCurrentSubGoal()
        // overwrites it to COMPLETED — causing GOAL_FULFILLED instead of GOAL_EXHAUSTED.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("s1", "S1", false, "root"); // setAsCurrent=false → currentSubGoalId stays null

        // Simulate T1-BZ: root marked GIVEN_UP (T1-CA cascades to s1)
        Progression.of(service).markGoalGivenUp("root");

        // currentSubGoalId is null, root is GIVEN_UP — calling getCurrentSubGoal() must NOT
        // clobber root back to COMPLETED
        GoalEntity result = service.currentSubGoalEntity();

        assertThat(result).isNull();
        assertThat(service.getGoalById("root").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void getCurrentSubGoal_T1CB_whenRootCompletedAndCurrentSubGoalIdNull_returnsNull() {
        // Ensure the existing COMPLETED guard still works correctly after the GIVEN_UP guard is added.
        // T1-DD: complete the leaf first so root completion is allowed by the active-descendants guard.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("s1", "S1", false, "root");
        Progression.of(service).markGoalCompleted("s1");
        Progression.of(service).markGoalCompleted("root");

        GoalEntity result = service.currentSubGoalEntity();

        assertThat(result).isNull();
        assertThat(service.getGoalById("root").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    // --- T1-DB: getCurrentSubGoal recovers null pointer when active replacements exist ---

    @Test
    void getCurrentSubGoal_T1DB_whenCurrentSubGoalIdNullButActiveReplacementsExist_advancesPointer() {
        // Reproduces the T2-CH deadlock: first replacement fulfils → pointer goes null,
        // then planner injects more replacements, but currentSubGoalId stays null forever.
        Commands.of(service).resetInitialGoal("root", "Root");

        // Simulate: original subgoal given up, replacement under it active
        Commands.of(service).addSubGoal("given-up-parent", "Original endpoint", false, "root");
        Progression.of(service).markGoalGivenUp("given-up-parent");

        // Add fresh replacement under the GIVEN_UP parent (T1-CP pattern)
        Commands.of(service).addSubGoal("replacement-1", "Replacement A", false, "given-up-parent");
        // currentSubGoalId is null (never set — simulates mid-cycle injection after pointer went null)

        var result = Progression.of(service).settleCurrentSubGoal();

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo("replacement-1");
    }

    // --- T2-BW: countUnmetCriteria ---

    @Test
    void countUnmetCriteria_unknownGoal_returnsOne() {
        assertThat(service.countUnmetCriteria("nonexistent")).isEqualTo(1);
    }

    @Test
    void countUnmetCriteria_nullGoalId_returnsOne() {
        assertThat(service.countUnmetCriteria(null)).isEqualTo(1);
    }

    @Test
    void countUnmetCriteria_noCriteria_returnsOne() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("s1", "Do something", false, "root");
        // no acceptance criteria set

        assertThat(service.countUnmetCriteria("s1")).isEqualTo(1);
    }

    @Test
    void countUnmetCriteria_allPassing_returnsZero() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("s1", "Do something", false, "root");
        Commands.of(service).setAcceptanceCriteria("s1", List.of("Criterion A", "Criterion B"));
        Commands.of(service).saveCriteriaPassStatus("s1", java.util.Map.of(1, true, 2, true));

        assertThat(service.countUnmetCriteria("s1")).isEqualTo(0);
    }

    @Test
    void countUnmetCriteria_somePassingSomeNot_returnsUnmetCount() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("s1", "Do something", false, "root");
        Commands.of(service).setAcceptanceCriteria("s1", List.of("Criterion A", "Criterion B", "Criterion C"));
        Commands.of(service).saveCriteriaPassStatus("s1", java.util.Map.of(1, true, 2, false));
        // index 3 absent → unmet

        assertThat(service.countUnmetCriteria("s1")).isEqualTo(2); // indices 2 and 3
    }

    // --- T2-BW: getGlobalAnalysisInjectionBudget ---

    // --- T1-CJ: getCurrentSubGoal delegates root completion to autoCompleteRootIfSatisfied ---

    @Test
    void getCurrentSubGoal_T1CJ_majorityGivenUpChildren_marksRootGivenUpNotCompleted() {
        // Reproduces: currentSubGoalId == null + all direct children GIVEN_UP → root must end
        // GIVEN_UP (not COMPLETED) so that GOAL_EXHAUSTED is raised rather than GOAL_FULFILLED.
        Commands.of(service).resetInitialGoal("root", "Root");

        // Two GIVEN_UP children (majority = all, ratio = 0/2 = 0 < threshold 0.5)
        Commands.of(service).addSubGoal("s1", "Child one", false, "root");
        Commands.of(service).addSubGoal("s2", "Child two", false, "root");
        Progression.of(service).markGoalGivenUp("s1");
        Progression.of(service).markGoalGivenUp("s2");

        // currentSubGoalId is null (both subgoals are terminal)
        service.setCurrentCycleContext(CycleContextData.builder().build());

        var result = Progression.of(service).settleCurrentSubGoal();

        assertThat(result).isNull();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isTrue();
    }

    @Test
    void getCurrentSubGoal_T1CJ_majorityCompletedChildren_marksRootCompleted() {
        // Verify the COMPLETED path still works after the T1-CJ delegation change.
        Commands.of(service).resetInitialGoal("root", "Root");

        Commands.of(service).addSubGoal("s1", "Child one", false, "root");
        Commands.of(service).addSubGoal("s2", "Child two", false, "root");
        seedCriteriaPassed("s1", "s2");
        Progression.of(service).markGoalCompleted("s1");
        Progression.of(service).markGoalCompleted("s2");

        service.setCurrentCycleContext(CycleContextData.builder().build());

        var result = Progression.of(service).settleCurrentSubGoal();

        assertThat(result).isNull();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isFalse();
    }

    // --- T1-CP: replacement subgoals nested under GIVEN_UP parent, not promoted to root ---

    @Test
    void getRemainingGoals_T1CP_excludesStaleOrphansUnderGivenUpParent() {
        // A stale orphan is an ACTIVE goal under a GIVEN_UP parent whose planningRunId
        // is older than the current run. In practice the cascade ensures these don't exist,
        // but the filter must handle them as a safety net.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("sg1", "Stagnated subgoal under root", true, "root");
        Commands.of(service).addSubGoal("old-child", "Old child of stagnated subgoal", false, "sg1");

        // Mark sg1 GIVEN_UP — cascade marks old-child GIVEN_UP too
        Progression.of(service).markGoalGivenUp("sg1");

        // Manually revert old-child to ACTIVE and stamp a prior planningRunId to simulate a stale orphan
        service.goalEntity("old-child").setStatus(GoalStatus.ACTIVE);
        service.goalEntity("old-child").getMetadata().put(GoalWorkingState.PLANNING_RUN, 0);

        List<GoalEntity> remaining = service.remainingGoalEntities();
        assertThat(remaining).extracting(GoalEntity::getId).doesNotContain("old-child");
    }

    @Test
    void getRemainingGoals_T1CP_includesFreshInjectionsUnderGivenUpParent() {
        // Fresh replacement goals injected under a GIVEN_UP parent (T1-CP) carry the
        // current planningRunId and must appear in getRemainingGoals().
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("sg1", "Stagnated subgoal under root", true, "root");
        Progression.of(service).markGoalGivenUp("sg1");

        // T1-CP: inject fresh replacement directly under the GIVEN_UP subgoal
        Commands.of(service).addSubGoal("fresh-replacement", "Fresh replacement subgoal with valid description", true, "sg1");

        List<GoalEntity> remaining = service.remainingGoalEntities();
        assertThat(remaining).extracting(GoalEntity::getId).contains("fresh-replacement");
    }

    // --- T2-DR: observation-ledger closure rejects any subgoal with unmet criteria ---

    @Test
    void autoCompleteRootIfSatisfied_T2DR_givenUpWithUnmetCriteria_blocksClosure() {
        // T2-DR replaces the first-wave ratio. Even if most subgoals completed cleanly,
        // a single GIVEN_UP subgoal whose acceptance criteria are not banked blocks
        // closure — root flips to GIVEN_UP + GOAL_EXHAUSTED.
        Commands.of(service).resetInitialGoal("root", "Root");

        Commands.of(service).addSubGoal("fw1", "First wave subgoal one", false, "root");
        Commands.of(service).addSubGoal("fw2", "First wave subgoal two", false, "root");
        seedCriteriaPassed("fw1", "fw2");
        Progression.of(service).markGoalCompleted("fw1");
        Progression.of(service).markGoalCompleted("fw2");

        // Later-wave feature subgoal: criteria declared but never banked → unmet
        Commands.of(service).addSubGoal("fw3", "Later feature missing implementation", false, "root");
        Commands.of(service).setAcceptanceCriteria("fw3", List.of("done"));
        Progression.of(service).markGoalGivenUp("fw3");
        assertThat(service.getGoalById("fw3").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isTrue();
    }

    // --- T1-DG: beginPlanningRun increments and stamps the run-id on the root ---

    @Test
    void beginPlanningRun_incrementsCounterAndStampsOnRoot() {
        // Each invocation must advance the counter by 1 and mirror the new value onto the root
        // goal's metadata so that future starts can resume from the correct run-id.
        Commands.of(service).resetInitialGoal("root", "Root");
        int before = (int) service.rootGoalEntity().getMetadata().getOrDefault(GoalWorkingState.PLANNING_RUN, 0);

        int first = com.walpro.autobuilder.testsupport.Commands.of(service).beginPlanningRun();
        int second = com.walpro.autobuilder.testsupport.Commands.of(service).beginPlanningRun();
        int third = com.walpro.autobuilder.testsupport.Commands.of(service).beginPlanningRun();

        assertThat(first).isEqualTo(before + 1);
        assertThat(second).isEqualTo(before + 2);
        assertThat(third).isEqualTo(before + 3);
        assertThat(service.getRootGoal().getMetadata().get(GoalWorkingState.PLANNING_RUN)).isEqualTo(third);
    }

    @Test
    void addSubGoalAfterBeginPlanningRun_stampsSubgoalsWithCurrentRunId() {
        // T1-DG: subgoals injected after beginPlanningRun() carry the new run-id, allowing the
        // T1-CQ first-wave filter to distinguish replan waves from the original plan.
        Commands.of(service).resetInitialGoal("root", "Root");

        Commands.of(service).addSubGoal("fw1", "First wave one", false, "root");
        int firstWaveRunId = (int) service.getGoalById("fw1").getMetadata().get(GoalWorkingState.PLANNING_RUN);

        com.walpro.autobuilder.testsupport.Commands.of(service).beginPlanningRun();
        Commands.of(service).addSubGoal("sw1", "Second wave one", false, "root");
        int secondWaveRunId = (int) service.getGoalById("sw1").getMetadata().get(GoalWorkingState.PLANNING_RUN);

        assertThat(secondWaveRunId).isEqualTo(firstWaveRunId + 1);
    }

    @Test
    void autoCompleteRootIfSatisfied_T2DR_allWavesBankedTrue_marksRootCompleted() {
        // T2-DR: planning-wave grouping is irrelevant under the observation-ledger rule. Any
        // mix of waves passes closure as long as every subgoal is COMPLETED-with-banked or
        // SUBSUMED. Here a later wave is subsumed.
        Commands.of(service).resetInitialGoal("root", "Root");

        for (int i = 1; i <= 8; i++) {
            Commands.of(service).addSubGoal("fw" + i, "First wave subgoal " + i, false, "root");
            seedCriteriaPassed("fw" + i);
            Progression.of(service).markGoalCompleted("fw" + i);
        }

        com.walpro.autobuilder.testsupport.Commands.of(service).beginPlanningRun();
        for (int i = 1; i <= 7; i++) {
            Commands.of(service).addSubGoal("sw" + i, "Second wave subgoal " + i, false, "root");
            seedCriteriaPassed("sw" + i);
            Progression.of(service).transitionGoal("sw" + i, GoalStatus.SUBSUMED, "covered by the first wave");
            assertThat(service.getGoalById("sw" + i).getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        }

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isFalse();
    }

    // --- T1-DH: pre-plan auto-complete fires before re-plan callback ---

    @Test
    void promoteCurrentSubGoal_T1DH_lastBankedSubgoalCompletes_skipsReplanCallback() {
        // T1-DH integration under T2-DR: with 7 completed-with-banked-criteria siblings plus one
        // ACTIVE banked subgoal, promoting the last one satisfies the observation ledger and the
        // pre-plan auto-complete check fires before any planner re-entry — root is marked
        // COMPLETED and the planner callback is never invoked.
        PlanningCallback mockCallback = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(mockCallback);

        Commands.of(service).resetInitialGoal("root", "Root");
        for (int i = 1; i <= 7; i++) {
            Commands.of(service).addSubGoal("fw" + i, "First wave subgoal " + i, false, "root");
            seedCriteriaPassed("fw" + i);
            Progression.of(service).markGoalCompleted("fw" + i);
        }
        Commands.of(service).addSubGoal("fw8", "Last first wave subgoal", true, "root");
        seedCriteriaPassed("fw8");
        assertEquals("fw8", service.getCurrentSubGoal().getId());

        Progression.of(service).promoteCurrentSubGoal();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());
    }

    @Test
    void promoteCurrentSubGoal_T1DH_lastFirstWaveBelowRatio_marksRootGivenUpAndSkipsCallback() {
        // T1-DH: when the final promotion pushes the ratio below threshold, autoComplete marks
        // root GIVEN_UP and the re-plan callback is still skipped. The loop halts via the
        // GOAL_EXHAUSTED signal raised by autoComplete rather than churning through more LLM
        // calls on a structurally-failed branch.
        PlanningCallback mockCallback = mock(PlanningCallback.class);
        com.walpro.autobuilder.testsupport.Progression.of(service).setPlanningCallback(mockCallback);

        Commands.of(service).resetInitialGoal("root", "Root");
        for (int i = 1; i <= 5; i++) {
            Commands.of(service).addSubGoal("fw" + i, "First wave subgoal " + i, false, "root");
            Progression.of(service).markGoalGivenUp("fw" + i);
        }
        Commands.of(service).addSubGoal("fw6", "Last first wave subgoal", true, "root");
        assertEquals("fw6", service.getCurrentSubGoal().getId());

        CycleContextData ctx = CycleContextData.builder().evaluationFeedback("test").build();
        service.setCurrentCycleContext(ctx);

        Progression.of(service).promoteCurrentSubGoal();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isTrue();
        verify(mockCallback, never()).planInto(any(CycleContextData.class), anyString());
    }

    // --- T1-CN: stale REPLAN_REQUESTED must not block root completion when all children are terminal ---

    @Test
    void getCurrentSubGoal_T1CN_allChildrenTerminal_withReplanPending_marksRootCompleted() {
        // Reproduces: currentSubGoalId == null + all direct children COMPLETED + REPLAN_REQUESTED present.
        // The stale REPLAN_REQUESTED was raised by T1-BK in a prior cycle (dedup-blocked injection),
        // but all work is genuinely done — root must be marked COMPLETED and planner not re-entered.
        Commands.of(service).resetInitialGoal("root", "Root");

        Commands.of(service).addSubGoal("s1", "Child one", false, "root");
        Commands.of(service).addSubGoal("s2", "Child two", false, "root");
        seedCriteriaPassed("s1", "s2");
        Progression.of(service).markGoalCompleted("s1");
        Progression.of(service).markGoalCompleted("s2");

        // Inject stale REPLAN_REQUESTED into the cycle context
        CycleContextData ctxWithReplan = CycleContextData.builder().build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "test-stale-replan", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
        service.setCurrentCycleContext(ctxWithReplan);

        var result = Progression.of(service).settleCurrentSubGoal();

        assertThat(result).isNull();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    // ── T3-BN: coverage retrospective ──────────────────────────────────────

    private void buildLowRatioTree() {
        // 4 GIVEN_UP, 2 COMPLETED → ratio = 2/6 ≈ 0.33 ≤ 0.5 threshold → normally GIVEN_UP
        Commands.of(service).resetInitialGoal("root", "Build a REST API with POST /members and GET /members endpoints");
        Commands.of(service).addSubGoal("g1", "POST /members endpoint", false, "root");
        Commands.of(service).addSubGoal("g2", "GET /members endpoint", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid text", false, "root");
        Commands.of(service).addSubGoal("g4", "Child four valid text", false, "root");
        Commands.of(service).addSubGoal("g5", "Child five valid text", false, "root");
        Commands.of(service).addSubGoal("g6", "Child six valid text", false, "root");
        Progression.of(service).markGoalGivenUp("g1");
        Progression.of(service).markGoalGivenUp("g2");
        Progression.of(service).markGoalGivenUp("g3");
        Progression.of(service).markGoalGivenUp("g4");
        Progression.of(service).markGoalCompleted("g5");
        Progression.of(service).markGoalCompleted("g6");
        service.setCurrentCycleContext(CycleContextData.builder().build());
    }

    @Test
    void autoCompleteRootIfSatisfied_lowRatio_noRetro_proceedsToGivenUp() {
        // Regression guard: low ratio with no retrospective wired → GIVEN_UP as before.
        buildLowRatioTree();

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isTrue();
    }

    // ── T2-CH: active-descendants guard ────────────────────────────────────

    @Test
    void autoCompleteRootIfSatisfied_T2CH_givenUpChildWithActiveDescendant_defersCompletion() {
        // T2-CH regression test: the session-2026-04-21 failure mode.
        // Planner injected replacement subgoals under a GIVEN_UP child (T1-CP).
        // autoCompleteRootIfSatisfied must defer when those replacements are still ACTIVE,
        // not immediately mark root COMPLETED because the first-wave ratio is > threshold.
        Commands.of(service).resetInitialGoal("root", "REST API with GET /loans endpoint");
        // First wave: 6 COMPLETED + 1 GIVEN_UP = 7 children → ratio 6/7 ≈ 0.86 > 0.5
        Commands.of(service).addSubGoal("g1", "Child one valid text", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid text", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid text", false, "root");
        Commands.of(service).addSubGoal("g4", "Child four valid text", false, "root");
        Commands.of(service).addSubGoal("g5", "Child five valid text", false, "root");
        Commands.of(service).addSubGoal("g6", "Child six valid text", false, "root");
        Commands.of(service).addSubGoal("g7", "Implement GET /loans endpoint", false, "root");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("g2");
        Progression.of(service).markGoalCompleted("g3");
        Progression.of(service).markGoalCompleted("g4");
        Progression.of(service).markGoalCompleted("g5");
        Progression.of(service).markGoalCompleted("g6");
        Progression.of(service).markGoalGivenUp("g7");
        // T1-CP: planner injected a replacement under the GIVEN_UP g7 — this is ACTIVE
        Commands.of(service).addSubGoal("r1", "Add GET /loans retrieval logic", true, "g7");

        service.setCurrentCycleContext(CycleContextData.builder().build());

        Progression.of(service).autoCompleteRootIfSatisfied();

        // Must defer — r1 is still ACTIVE under a GIVEN_UP first-wave child
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(DerivedFacts.goalExhausted(service.getCurrentCycleContext())).isFalse();
        assertThat(service.getCurrentCycleContext().hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isFalse();
    }

    @Test
    void autoCompleteRootIfSatisfied_T2CH_givenUpChildWithTerminalDescendant_proceeds() {
        // T2-CH: once the replacement under the GIVEN_UP child is also terminal,
        // auto-completion must fire normally (not defer forever).
        Commands.of(service).resetInitialGoal("root", "REST API");
        Commands.of(service).addSubGoal("g1", "Child one valid text", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid text", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid text", false, "root");
        seedCriteriaPassed("g1", "g2", "g3");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("g2");
        Progression.of(service).transitionGoal("g3", GoalStatus.SUBSUMED, "covered by its siblings");
        // Replacement under g3 — also subsumed
        Commands.of(service).addSubGoal("r1", "Replacement for child three", false, "g3");
        seedCriteriaPassed("r1");
        Progression.of(service).transitionGoal("r1", GoalStatus.SUBSUMED, "covered by its siblings");

        service.setCurrentCycleContext(CycleContextData.builder().build());

        Progression.of(service).autoCompleteRootIfSatisfied();

        // No active descendants → auto-complete fires. 2/3 = 0.67 > 0.5 → COMPLETED
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    // ── triggerManualCoverageReview ──────────────────────────────────────────

    @Test
    void triggerManualCoverageReview_findsGaps_injectsSubgoalsAndRaisesReplan() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API with all endpoints");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Commands.of(service).addSubGoal("g2", "Implement POST /loans endpoint", false, "root");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalGivenUp("g2");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(any(), any()))
                .thenReturn(List.of("Implement GET /loans endpoint"));
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        CoverageReviewResult result = service.triggerManualCoverageReview();

        assertThat(result.injected()).containsExactly("Implement GET /loans endpoint");
        assertThat(result.dropped()).isZero();
        assertThat(service.getSubGoals("root")).anyMatch(g -> g.getDescription().contains("GET /loans"));
        assertThat(service.getCurrentCycleContext().hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isTrue();
    }

    @Test
    void triggerManualCoverageReview_noGaps_returnsEmpty() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Progression.of(service).markGoalCompleted("g1");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(any(), any())).thenReturn(List.of());
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        CoverageReviewResult result = service.triggerManualCoverageReview();

        assertThat(result.injected()).isEmpty();
        assertThat(service.getCurrentCycleContext().hasOpenRequest(BasicSignals.REPLAN_REQUESTED)).isFalse();
    }

    @Test
    void triggerManualCoverageReview_completedRoot_resetsToActive() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("root");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(any(), any()))
                .thenReturn(List.of("Implement POST /books endpoint"));
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        service.triggerManualCoverageReview();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void triggerManualCoverageReview_givenUpRoot_resetsToActive() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Progression.of(service).markGoalGivenUp("g1");
        Progression.of(service).markGoalGivenUp("root");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(any(), any()))
                .thenReturn(List.of("Implement POST /books endpoint"));
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        service.triggerManualCoverageReview();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void triggerManualCoverageReview_retroNotWired_returnsEmpty() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Progression.of(service).markGoalGivenUp("g1");
        // No retro wired

        CoverageReviewResult result = service.triggerManualCoverageReview();

        assertThat(result.injected()).isEmpty();
    }

    @Test
    void triggerManualCoverageReview_injectedGoalsJoinFirstWave() {
        // Injected goals get planningRunId=0 so they join the first-wave minimum.
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Implement GET /books endpoint", false, "root");
        Progression.of(service).markGoalGivenUp("g1");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(any(), any()))
                .thenReturn(List.of("Implement POST /books endpoint"));
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        service.triggerManualCoverageReview();

        GoalEntity injected = service.subGoalEntities("root").stream()
                .filter(g -> g.getDescription().contains("POST /books"))
                .findFirst().orElseThrow();
        assertThat(injected.getMetadata().get(GoalWorkingState.PLANNING_RUN)).isEqualTo(0);
    }

    // ── T1-DD: parent terminal status must reconcile with descendants ──────────

    @Test
    void markGoalCompleted_T1DD_parentWithActiveChild_isNoOpAndRePointsCurrent() {
        // A parent must not flip to COMPLETED while a direct child is still ACTIVE.
        // The guard refuses the flip and re-points currentSubGoalId to the active leaf
        // so the descendant remains reachable.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("child", "Child subgoal valid description", false, "parent");

        // Force currentSubGoalId off the child to verify the guard re-points it.
        com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("parent");

        Progression.of(service).markGoalCompleted("parent");

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("child").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getCurrentSubGoal()).isNotNull();
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("child");
    }

    @Test
    void markGoalCompleted_T1DD_parentWithAllTerminalChildren_proceeds() {
        // Regression check: when every direct child is terminal, completion must still fire. (A given-up child is
        // required since T4-MD D2 -- its position no longer makes it optional -- so it would block; see
        // SubgoalRequirednessTest. A subsumed one is terminal and lets the parent close.)
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("c1", "First child valid description", false, "parent");
        Commands.of(service).addSubGoal("c2", "Second child valid description", false, "parent");
        Progression.of(service).markGoalCompleted("c1");
        Progression.of(service).transitionGoal("c2", GoalStatus.SUBSUMED, "covered by its sibling");

        Progression.of(service).markGoalCompleted("parent");

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void markGoalCompleted_T1DD_rootWithAllTerminalChildren_completes() {
        // Root-completion path under T2-DR: when every descendant subgoal has banked criteria
        // (COMPLETED or auto-promoted SUBSUMED) the observation ledger is clear and root completes.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Child one valid description", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid description", false, "root");
        Commands.of(service).addSubGoal("g3", "Child three valid description", false, "root");
        seedCriteriaPassed("g1", "g2", "g3");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("g2");
        Progression.of(service).transitionGoal("g3", GoalStatus.SUBSUMED, "covered by its siblings");
        service.setCurrentCycleContext(CycleContextData.builder().build());

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void applyGoalProgress_T1DD_nonCurrentFulfilledWithActiveDescendants_isNoOp() {
        // The non-current FULFILLED branch routes through markGoalCompleted, so the guard
        // applies there too: a node with ACTIVE direct children stays ACTIVE.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("child", "Child subgoal valid description", false, "parent");
        Commands.of(service).addSubGoal("other", "Other current subgoal valid description", false, "root");
        com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("other"); // make 'parent' non-current

        Progression.of(service).applyGoalProgress("parent", GoalProgressState.FULFILLED);

        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getGoalById("child").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void assertGoalTreeIntegrity_T1DD_completedNodeWithActiveChild_reportsViolation() {
        // The integrity walk must surface pre-existing violations even though the guard prevents
        // new ones. Force the bad state by setting status directly on the entity.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("child", "Child subgoal valid description", false, "parent");
        // Bypass the guard by manipulating the entity directly (simulates a regression).
        service.goalEntity("parent").setStatus(GoalStatus.COMPLETED);

        int violations = service.assertGoalTreeIntegrity();

        assertThat(violations).isEqualTo(1);
    }

    @Test
    void assertGoalTreeIntegrity_T1DD_cleanTree_reportsNoViolations() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Child one valid description", false, "root");
        Commands.of(service).addSubGoal("g2", "Child two valid description", false, "root");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalGivenUp("g2");

        int violations = service.assertGoalTreeIntegrity();

        assertThat(violations).isZero();
    }

    // ── T1-CZ: analysis-spawned children must not cascade-abandon a criteria-satisfied parent ──

    @Test
    void addSubGoal_plannerRole_doesNotTagSpawnedBy() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("p1", "Planner child valid description", false, "root", "planner", null);
        GoalEntity goal = service.goalEntity("p1");
        assertThat(goal.getMetadata().containsKey("spawnedBy")).isFalse();
    }

    @Test
    void exhaustParentIfStuck_mixedRegularAndAnalysisChildren_firesOnRegularThreshold() {
        // 3 regular children GIVEN_UP (threshold=3 → fires), 1 analysis child also GIVEN_UP.
        // The analysis child should not affect the threshold or block exhaustion.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent valid description", false, "root");
        Commands.of(service).addSubGoal("r1", "Regular child one valid description", false, "parent");
        Commands.of(service).addSubGoal("r2", "Regular child two valid description", false, "parent");
        Commands.of(service).addSubGoal("r3", "Regular child three valid description", false, "parent");
        Commands.of(service).addSubGoal("a1", "Analysis child valid description", false, "parent", "analysis", null);
        Progression.of(service).applyGoalProgress("r1", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("r2", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("r3", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("a1", GoalProgressState.GIVEN_UP);

        boolean result = Progression.of(service).exhaustParentIfStuck("a1", 3);

        assertThat(result).isTrue();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void exhaustParentIfStuck_analysisChildrenAloneDoNotMeetRegularThreshold_noExhaustion() {
        // 2 regular children still active; analysis children GIVEN_UP — threshold not met by regular count.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent valid description", false, "root");
        Commands.of(service).addSubGoal("r1", "Regular child one valid description", true, "parent");
        Commands.of(service).addSubGoal("r2", "Regular child two valid description", false, "parent");
        Commands.of(service).addSubGoal("a1", "Analysis child valid description", false, "parent", "analysis", null);
        Commands.of(service).addSubGoal("a2", "Analysis child two valid description", false, "parent", "analysis", null);
        Progression.of(service).applyGoalProgress("a1", GoalProgressState.GIVEN_UP);
        Progression.of(service).applyGoalProgress("a2", GoalProgressState.GIVEN_UP);
        // r1 and r2 still ACTIVE

        boolean result = Progression.of(service).exhaustParentIfStuck("a2", 3);

        assertThat(result).isFalse();
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    // ── T1-DE: coverage-review dedup and session budget ──────────────────────────

    @Test
    void triggerManualCoverageReview_dropsParaphrasedGivenUpProposals() {
        Commands.of(service).resetInitialGoal("root", "Build a REST API");
        Commands.of(service).addSubGoal("g1", "Already tried feature", false, "root");
        Progression.of(service).markGoalGivenUp("g1");

        CoverageRetrospectiveService retro = mock(CoverageRetrospectiveService.class);
        when(retro.findMissingFeatures(ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenReturn(List.of("Already tried feature paraphrase", "Fresh new feature to implement"));
        service.setCoverageRetrospectiveService(retro);
        service.setCurrentCycleContext(CycleContextData.builder().build());

        GoalSimilarityService mockSimilarity = mock(GoalSimilarityService.class);
        when(mockSimilarity.countGivenUpMatches("Already tried feature paraphrase")).thenReturn(1L);
        when(mockSimilarity.countGivenUpMatches("Fresh new feature to implement")).thenReturn(0L);
        service.setGoalSimilarityService(mockSimilarity);

        CoverageReviewResult result = service.triggerManualCoverageReview();

        assertThat(result.injected()).containsExactly("Fresh new feature to implement");
        assertThat(result.dropped()).isEqualTo(1);
    }

    // ---------------------------------------------------------------------------------
    // T1-EL: repairCurrentSubGoalIfStale
    // ---------------------------------------------------------------------------------

    @Test
    void repairCurrentSubGoalIfStale_returnsNull_whenPointerHealthy() {
        Commands.of(service).resetInitialGoal("root", "Main");
        Commands.of(service).addSubGoal("a", "Step A", true, "root");

        GoalPlannerService.SubGoalRepair repair = service.repairCurrentSubGoalIfStale();

        assertThat(repair).isNull();
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("a");
    }

    @Test
    void repairCurrentSubGoalIfStale_returnsNull_whenPointerNull() {
        Commands.of(service).resetInitialGoal("root", "Main");
        // No subgoals — currentSubGoalId is null.

        GoalPlannerService.SubGoalRepair repair = service.repairCurrentSubGoalIfStale();

        assertThat(repair).isNull();
    }

    @Test
    void repairCurrentSubGoalIfStale_repairs_whenPointerReferencesGivenUpGoal() {
        Commands.of(service).resetInitialGoal("root", "Main");
        Commands.of(service).addSubGoal("a", "Step A (will be given up)", false, "root");
        Commands.of(service).addSubGoal("b", "Step B (active replacement)", false, "root");

        // Force the pointer onto "a", then mark "a" GIVEN_UP without going through promotion
        // (mirrors the 22:39 cascade situation where the pointer survived the cascade).
        com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("a");
        Progression.of(service).markGoalGivenUp("a");
        // markGoalGivenUp's cascade fallback may have advanced the pointer; force it back so
        // we exercise the repair path explicitly.
        // Reach in via reflection to set the field — package-private would be cleaner but the
        // test asserts the invariant that the public repair API rescues the loop.
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "a");

        GoalPlannerService.SubGoalRepair repair = service.repairCurrentSubGoalIfStale();

        assertThat(repair).isNotNull();
        assertThat(repair.oldId()).isEqualTo("a");
        assertThat(repair.newId()).isEqualTo("b");
        assertThat(repair.reason()).isEqualTo("given_up");
        assertThat(service.getCurrentSubGoal().getId()).isEqualTo("b");
    }

    @Test
    void repairCurrentSubGoalIfStale_repairs_whenPointerReferencesMissingGoal() {
        Commands.of(service).resetInitialGoal("root", "Main");
        Commands.of(service).addSubGoal("a", "Step A", true, "root");

        // Force pointer to a non-existent id.
        com.walpro.autobuilder.testsupport.PlannerPointer.point(service, "ghost-id");

        GoalPlannerService.SubGoalRepair repair = service.repairCurrentSubGoalIfStale();

        assertThat(repair).isNotNull();
        assertThat(repair.oldId()).isEqualTo("ghost-id");
        assertThat(repair.newId()).isEqualTo("a");
        assertThat(repair.reason()).isEqualTo("missing");
    }

    // ── T2-DR: observation-ledger closure rule ────────────────────────────────────

    @Test
    void autoCompleteRootIfSatisfied_T2DR_criteriaLessCompletedPasses() {
        // Revised 2026-06-12 (was: criteria-less blocks regardless of status). A COMPLETED
        // goal with no declared criteria was accepted by the evaluation that promoted it —
        // blocking it starves root closure on bookkeeping (2 of the 4 final blockers in the
        // 23:57 run). A GIVEN_UP goal without criteria still blocks: abandoned work with no
        // observation of coverage.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "First subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("g2", "Legacy subgoal valid description", false, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalCompleted("g2"); // criteria-less, COMPLETED → passes closure

        service.setCurrentCycleContext(CycleContextData.builder().build());
        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void autoCompleteRootIfSatisfied_T2DR_criteriaLessGivenUpBlocks() {
        // The other half of the split above (one root per project journal): a criteria-less GIVEN_UP still blocks.
        Commands.of(service).resetInitialGoal("root2", "Root2");
        service.setCurrentCycleContext(CycleContextData.builder().build());
        Commands.of(service).addSubGoal("h1", "Subgoal valid description", false, "root2");
        seedCriteriaPassed("h1");
        Progression.of(service).markGoalCompleted("h1");
        Commands.of(service).addSubGoal("h2", "Abandoned criteria-less subgoal", false, "root2");
        Progression.of(service).markGoalGivenUp("h2", "abandoned");

        Progression.of(service).autoCompleteRootIfSatisfied();
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    @Test
    void autoCompleteRootIfSatisfied_T2DR_activeDescendant_defersClosure() {
        // T2-DR: an ACTIVE descendant of any depth defers closure. Replaces the prior
        // T2-CH guard which only inspected GIVEN_UP first-wave children for active replacements.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "First subgoal valid description", false, "root");
        Commands.of(service).addSubGoal("g2", "GivenUp subgoal valid description", false, "root");
        seedCriteriaPassed("g1");
        Progression.of(service).markGoalCompleted("g1");
        Progression.of(service).markGoalGivenUp("g2");
        Commands.of(service).addSubGoal("r1", "Replacement active descendant", false, "g2");
        seedCriteriaPassed("r1");

        service.setCurrentCycleContext(CycleContextData.builder().build());
        Progression.of(service).autoCompleteRootIfSatisfied();

        // r1 is still ACTIVE → closure must defer
        assertThat(service.getRootGoal().getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void markGoalGivenUp_T2DR_subgoalWithUnmetCriteria_staysGivenUp() {
        // T2-DR: GIVEN_UP without banked criteria stays GIVEN_UP (and blocks closure).
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("g1", "Subgoal valid description", false, "root");
        Commands.of(service).setAcceptanceCriteria("g1", List.of("done"));
        // No saveCriteriaPassStatus → criterion 1 is null/unmet

        Progression.of(service).markGoalGivenUp("g1");

        assertThat(service.getGoalById("g1").getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
    }

    // ── T1-EK: adoption of merge-bearing children stranded under GIVEN_UP parent ──

    @Test
    void markGoalGivenUp_T1EK_mergeBearingChildAdoptedToGrandparent() {
        // T1-EK: when the T1-EJ guard fires, the protected merge-bearing child is reparented
        // to its grandparent so the loop can still reach it.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("mid", "Intermediate parent", false, "root");
        Commands.of(service).addSubGoal("leaf", "Merge-bearing leaf", false, "mid");
        service.incrementGoalMergeCount("leaf");

        Progression.of(service).markGoalGivenUp("mid");

        GoalEntity leaf = service.goalEntity("leaf");
        assertThat(leaf.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        // Grandparent of "leaf" is "root" (since its parent "mid" was given up).
        assertThat(leaf.getParentId()).isEqualTo("root");
        assertThat(leaf.getMetadata().get("adoptedFromParentId")).isEqualTo("mid");
        assertThat(leaf.getMetadata().get("adoptionReason")).asString().contains("parent given up");
    }

    @Test
    void markGoalGivenUp_T1EK_adoptedChildReachableViaGetRemainingGoals() {
        // T1-EK acceptance criterion: the adopted child appears in getRemainingGoals().
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("mid", "Intermediate parent", false, "root");
        Commands.of(service).addSubGoal("leaf", "Merge-bearing leaf", false, "mid");
        service.incrementGoalMergeCount("leaf");

        Progression.of(service).markGoalGivenUp("mid");

        List<GoalEntity> remaining = service.remainingGoalEntities();
        assertThat(remaining).extracting(GoalEntity::getId).contains("leaf");
    }

    @Test
    void markGoalGivenUp_T1EK_grandparentGivenUp_adoptsToRoot() {
        // T1-EK: if the grandparent is also GIVEN_UP, the child is adopted to the root goal
        // rather than left under a dead ancestor.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("gp", "Grandparent", false, "root");
        Commands.of(service).addSubGoal("mid", "Intermediate parent", false, "gp");
        Commands.of(service).addSubGoal("leaf", "Merge-bearing leaf", false, "mid");
        service.incrementGoalMergeCount("leaf");
        Progression.of(service).transitionGoal("gp", GoalStatus.GIVEN_UP, null); // cascade gives up mid; leaf protected and adopted

        GoalEntity leaf = service.goalEntity("leaf");
        assertThat(leaf.getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(leaf.getParentId()).isEqualTo("root");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // T4-BC: transitionGoal per-intent contract
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void transitionGoal_FULFILLED_banksAllCriteriaTrue_andFlipsCompleted() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("sub", "Sub", true, "root");
        Commands.of(service).setAcceptanceCriteria("sub", List.of("c1", "c2", "c3"));

        Progression.of(service).transitionGoal("sub", GoalStatus.COMPLETED, "rationale");

        GoalEntity sub = service.goalEntity("sub");
        assertThat(sub.getStatus()).isEqualTo(GoalStatus.COMPLETED);
        var passStatus = service.getCriteriaPassStatus(sub);
        assertThat(passStatus).containsEntry(1, true).containsEntry(2, true).containsEntry(3, true);
    }

    @Test
    void transitionGoal_FAILED_setsGivenUp_andLeavesCriteriaAlone() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("sub", "Sub", true, "root");
        Commands.of(service).setAcceptanceCriteria("sub", List.of("c1", "c2"));
        // Pre-set partial criteria status to verify FAILED does NOT clobber it.
        Commands.of(service).saveCriteriaPassStatus("sub", java.util.Map.of(1, true, 2, false));

        Progression.of(service).transitionGoal("sub", GoalStatus.GIVEN_UP, "exhausted");

        GoalEntity sub = service.goalEntity("sub");
        assertThat(sub.getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        var passStatus = service.getCriteriaPassStatus(sub);
        assertThat(passStatus).containsEntry(1, true).containsEntry(2, false);
    }

    @Test
    void transitionGoal_SUPERSEDED_setsSubsumedDirectly_skippingGivenUpAndCascade() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("sub", "Sub", true, "root");
        Commands.of(service).addSubGoal("child", "Child of sub", false, "sub");
        Commands.of(service).setAcceptanceCriteria("sub", List.of("c1"));

        Progression.of(service).transitionGoal("sub", GoalStatus.SUBSUMED, "replaced");

        GoalEntity sub = service.goalEntity("sub");
        assertThat(sub.getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        // Criteria are untouched — supersession does not claim the original work was done.
        assertThat(service.getCriteriaPassStatus(sub)).isEmpty();
        // No cascade — the child stays ACTIVE (the replacement work owns the obligation).
        GoalEntity child = service.goalEntity("child");
        assertThat(child.getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void transitionGoal_SUBSUMED_setsSubsumedDirectly() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("sub", "Sub", true, "root");

        Progression.of(service).transitionGoal("sub", GoalStatus.SUBSUMED, "build cleared");

        GoalEntity sub = service.goalEntity("sub");
        assertThat(sub.getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        assertThat(sub.getResolution()).isEqualTo("build cleared");
    }

    @Test
    void transitionGoal_SUBSUMED_withReason_storesStructuredMetadata() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("replaced", "Sub replaced by replanning", true, "root");
        Commands.of(service).addSubGoal("covered", "Sub passively covered", true, "root");

        Progression.of(service).transitionGoal("replaced", GoalStatus.SUBSUMED, "superseded by replanning",
                SubsumptionReason.REPLACED);
        Progression.of(service).transitionGoal("covered", GoalStatus.SUBSUMED, "build cleared",
                SubsumptionReason.COVERED);

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.goalEntity("replaced")))
                .containsEntry(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.SUBSUMPTION_REASON, "REPLACED");
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.goalEntity("covered")))
                .containsEntry(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.SUBSUMPTION_REASON, "COVERED");
    }

    @Test
    void transitionGoal_SUBSUMED_withoutReason_omitsMetadataKey() {
        Commands.of(service).resetInitialGoal("root", "Goal");
        Commands.of(service).addSubGoal("sub", "Sub", true, "root");

        Progression.of(service).transitionGoal("sub", GoalStatus.SUBSUMED, "no structured reason");

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(service.getGoalById("sub")))
                .doesNotContainKey(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.SUBSUMPTION_REASON);
    }

    // -----------------------------------------------------------------------------------
    // T1-ET Part B — markGoalCompleted outcome + promoteCurrentSubGoal no-clobber
    // -----------------------------------------------------------------------------------

    @Test
    void markGoalCompleted_T1ET_leafGoal_returnsCompletedOutcome() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("leaf", "Leaf", true, "root");

        MarkCompletedResult result = Progression.of(service).markGoalCompleted("leaf");

        assertThat(result).isInstanceOf(MarkCompletedResult.Completed.class);
        assertThat(result.goalId()).isEqualTo("leaf");
        assertThat(service.getGoalById("leaf").getStatus()).isEqualTo(GoalStatus.COMPLETED);
    }

    @Test
    void markGoalCompleted_T1ET_unknownGoal_returnsUnknownGoalOutcome() {
        Commands.of(service).resetInitialGoal("root", "Root");

        MarkCompletedResult result = Progression.of(service).markGoalCompleted("nope");

        assertThat(result).isInstanceOf(MarkCompletedResult.UnknownGoal.class);
    }

    @Test
    void markGoalCompleted_T1ET_parentWithActiveDescendants_returnsRefusedAndRepointsCurrentSubGoal() {
        // Parent goal with two ACTIVE leaves. Try to complete the parent — T1-DD should
        // refuse and re-point currentSubGoalId to one of the active leaves. T1-ET's outcome
        // record now carries that re-point so callers can react.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", true, "root");
        Commands.of(service).addSubGoal("leaf-a", "Leaf A", false, "parent");
        Commands.of(service).addSubGoal("leaf-b", "Leaf B", false, "parent");

        // Force currentSubGoalId to the parent so the refusal needs to relocate it.
        com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("parent");

        MarkCompletedResult result = Progression.of(service).markGoalCompleted("parent");

        assertThat(result).isInstanceOf(MarkCompletedResult.RefusedActiveDescendants.class);
        MarkCompletedResult.RefusedActiveDescendants refused =
                (MarkCompletedResult.RefusedActiveDescendants) result;
        assertThat(refused.activeChildCount()).isEqualTo(2);
        assertThat(refused.repointedCurrentSubGoalId()).isIn("leaf-a", "leaf-b");
        // Parent must remain ACTIVE — refusal blocked the flip.
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        // currentSubGoalId is now on an active leaf, not the parent.
        assertThat(service.getCurrentSubGoal().getId()).isIn("leaf-a", "leaf-b");
    }

    @Test
    void promoteCurrentSubGoal_T1ET_refusalEarlyReturn_doesNotClobberCurrentSubGoalId() {
        // Regression-lock for the `behaviour-2026-05-25_00-31-18.ndjson` 16-cycle zero-work
        // loop. Build a parent whose banked criteria came from child merges (here we just
        // assert the structure — currentSubGoalId on the parent, ACTIVE leaves remain). When
        // promoteCurrentSubGoal fires on the parent, T1-DD inside markGoalCompleted refuses;
        // promoteCurrentSubGoal must now early-return WITHOUT clobbering the leaf pointer
        // T1-DD just set.
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", true, "root");
        Commands.of(service).addSubGoal("leaf-a", "Leaf A", false, "parent");
        Commands.of(service).addSubGoal("leaf-b", "Leaf B", false, "parent");
        com.walpro.autobuilder.testsupport.Commands.of(service).setCurrentSubGoal("parent");

        boolean promoted = Progression.of(service).promoteCurrentSubGoal();

        // We DID move (T1-DD re-pointed), so the promote call returns true.
        assertThat(promoted).isTrue();
        // Parent stays ACTIVE — refusal stood.
        assertThat(service.getGoalById("parent").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        // currentSubGoalId is on an active leaf — NOT clobbered to null, NOT the parent.
        assertThat(service.getCurrentSubGoal()).isNotNull();
        assertThat(service.getCurrentSubGoal().getId()).isIn("leaf-a", "leaf-b");
    }

    @Test
    void hasNoActiveDescendants_T1ET_emptySubtreeReturnsTrue() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("leaf", "Leaf", true, "root");

        assertThat(service.hasNoActiveDescendants("leaf")).isTrue();
    }

    @Test
    void hasNoActiveDescendants_T1ET_activeChildReturnsFalse() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", true, "root");
        Commands.of(service).addSubGoal("leaf", "Leaf", false, "parent");

        assertThat(service.hasNoActiveDescendants("parent")).isFalse();
    }

    @Test
    void hasNoActiveDescendants_T1ET_allDescendantsTerminalReturnsTrue() {
        Commands.of(service).resetInitialGoal("root", "Root");
        Commands.of(service).addSubGoal("parent", "Parent", true, "root");
        Commands.of(service).addSubGoal("leaf-a", "Leaf A", false, "parent");
        Commands.of(service).addSubGoal("leaf-b", "Leaf B", false, "parent");

        Progression.of(service).markGoalCompleted("leaf-a");
        Progression.of(service).markGoalCompleted("leaf-b");

        assertThat(service.hasNoActiveDescendants("parent")).isTrue();
    }

    @Test
    void transitionGoal_COMPLETED_viaNoDiffClose_banksCriteriaSoClosureRuleDoesNotBlock() {
        // Drives the T2-CC #NoDiff close path: the closer flips status COMPLETED and must
        // bank every criterion or T2-DR's closure rule will count the subgoal as a blocker
        // against root because criteriaPassStatus would otherwise be empty.
        Commands.of(service).resetInitialGoal("root", "Library API");
        Commands.of(service).addSubGoal("post-loans", "POST /loans creates a loan", true, "root");
        Commands.of(service).setAcceptanceCriteria("post-loans", List.of("c1", "c2", "c3", "c4"));

        Progression.of(service).transitionGoal("post-loans", GoalStatus.COMPLETED,
                "evolution #NoDiff — output already satisfies all criteria (T2-CC)");

        GoalEntity g = service.goalEntity("post-loans");
        assertThat(g.getStatus()).isEqualTo(GoalStatus.COMPLETED);
        assertThat(service.allCriteriaDefinedAndBanked("post-loans")).isTrue();
    }
}
