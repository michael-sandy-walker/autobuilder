package com.walpro.autobuilder.core.merge;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.goal.GoalEntities;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.structure.AdoptionManifest;
import com.walpro.autobuilder.build.ProtectedPaths;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.goal.SeedObligationsGenerator;
import com.walpro.autobuilder.run.goal.InputEntry;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.goal.IntentUse;
import com.walpro.autobuilder.goal.InputComparison;
/** T4-EC slice 4: one project brought into a finished one, as one operation on its live state. */
class ProjectInputServiceTest {

    private static final String SEED = "Build a coil.";
    private static final String INTENT = "Coils can be tied with knots.";

    @TempDir
    Path base;
    @TempDir
    Path brought;

    private FileService files;
    private GoalFixture goals;
    private AdoptionManifest manifest;
    private ProjectInputService service;
    private final CriteriaVerificationService verifier = mock(CriteriaVerificationService.class);
    private final InputComparison comparison = mock(InputComparison.class);

    private static void write(Path p, String text) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        files = new FileService(base.toString(), new ObjectMapper());
        write(base.resolve("output/pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>o</groupId><artifactId>coil</artifactId><version>1</version></project>");
        write(base.resolve("output/src/main/java/org/warp/Coil.java"), "package org.warp;\npublic class Coil { }\n");
        write(brought.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\npublic class Knot { }\n");
        write(brought.resolve("output/src/test/java/org/knot/KnotTest.java"), "package org.knot;\nclass KnotTest { }\n");
        write(brought.resolve("bootstrap/seed.txt"), "Tie knots.");
        write(brought.resolve("bootstrap/seed.obligations.txt"), com.walpro.autobuilder.run.goal.SeedObligationsFile.render("Tie knots.",
                List.of("A knot holds.", "gate: tests The suite passes.")));
        write(brought.resolve("meta/GoalStack.json"), """
                {"goalTree": {"id": "root-k", "description": "Tie knots", "type": "GOAL", "status": "COMPLETED",
                  "metadata": {"acceptanceCriteria": ["Knot exists", "Knot is final"], "criteriaPassStatus": {"1": true, "2": true}},
                  "subGoals": []}}
                """);

        goals = PlannerJournals.planner(files, mock(GoalGraphService.class), mock(GoalPlannerConfigProperties.class));
        com.walpro.autobuilder.testsupport.TreeSync.of(goals).load();
        Commands.of(goals).addInitialGoal("root", SEED);
        GoalEntities.root(goals).setStatus(GoalStatus.COMPLETED);

        manifest = new AdoptionManifest(files);
        TestRunGate gate = mock(TestRunGate.class);
        when(gate.runOnTree(anyString(), anyBoolean())).thenReturn(Optional.empty());
        when(gate.freshReport()).thenReturn(Optional.empty());
        when(verifier.structuralAnswer(anyString(), any(), any())).thenReturn(null);
        when(verifier.verifyWithTestRun(anyString(), any(), any())).thenReturn(Map.of(1, true, 2, false));
        ObjectProvider<SeedObligationsGenerator> none = mock(ObjectProvider.class);
        service = new ProjectInputService(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), files, manifest, gate, verifier, none, comparison);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "kernelPublisher",
                com.walpro.autobuilder.adapter.JournaledPublisherFixture.unopened(files));
    }

    /** T4-EG: the goal a kept import's intent landed as. */
    private GoalView intentGoal(String inputId) {
        return goals.getAllGoals().stream().filter(g -> g.getMetadata() != null && inputId.equals(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get("inputId"))
                && INTENT.equals(g.getDescription())).findFirst().orElseThrow();
    }

    private ProjectInputService.Report bring() throws IOException {
        return service.bring(new ProjectInputService.Request("knots", "run-k", brought, INTENT, "operator", false));
    }

    @Test
    void itLandsAsOneOperation_codeLedgerGoalsAndObligations() throws IOException {
        ProjectInputService.Report r = bring();

        assertThat(base.resolve("output/src/main/java/org/knot/Knot.java")).exists();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().entries()).hasSize(2);
        InputEntry input = com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().entries().get(1);
        assertThat(input.kind()).isEqualTo(InputEntry.KIND_PROJECT);
        assertThat(input.content()).isEqualTo(INTENT);
        assertThat(input.sourceRunId()).isEqualTo("run-k");

        // T4-EG: pending, it is not in the goal tree, and a finished project stays finished
        assertThat(r.goalId()).isNull();
        assertThat(goals.getAllGoals()).noneMatch(g -> g.getMetadata() != null && input.id().equals(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get("inputId")));
        assertThat(goals.getRootGoal().getStatus()).isEqualTo(GoalStatus.COMPLETED);

        service.keep(r.inputId(), "operator");

        assertThat(goals.getRootGoal().getStatus()).as("kept, a finished root reopens").isEqualTo(GoalStatus.ACTIVE);
        GoalView landed = intentGoal(input.id());
        assertThat(landed.getParentId()).isEqualTo("root");
        assertThat(goals.getCurrentSubGoal().getId()).isEqualTo(landed.getId());
        assertThat(goals.getAllGoals()).as("the import's root is not copied: one tree, one root")
                .noneMatch(g -> "Tie knots".equals(g.getDescription()));
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("A knot holds.");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().answeredByGate("tests")).contains("The suite passes.");
        assertThat(files.readFile("meta/inputs/" + input.id() + "/placed.txt")).contains("org/knot/Knot.java");
    }

    /** field122: closure read the intent's "use" as met; what it names is recorded for structure to answer at closure. */
    @Test
    void theTypesTheIntentSaysToUseAreRecordedByPath() throws IOException {
        when(comparison.typesToUse(anyString(), anyString(), any())).thenReturn(List.of("Knot"));
        bring();
        InputEntry input = com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().entries().get(1);
        assertThat(files.readFile("meta/inputs/" + input.id() + IntentUse.USES_FILE).strip())
                .isEqualTo("src/main/java/org/knot/Knot.java");
    }

    /** field119: a goal with no criteria could never close, and the run sat on it from 39/39 to its deadline. */
    @Test
    void theInputsGoalClosesOnWhatTheIntentAsks() throws IOException {
        ProjectInputService.Report r = bring();
        service.keep(r.inputId(), "operator");

        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(intentGoal(r.inputId())).get("acceptanceCriteria")).asList().isNotEmpty();
    }

    /**
     * T1-IJ: what the operator asks with an import is the project's specification, so its goal is required. Run
     * 2026-12-08_21-56-29: all 23 criteria were judged against the specification without it and called the loop's own.
     */
    @Test
    void whatAnImportAsksForIsStatedByTheSpecification_soItsGoalIsRequired() throws IOException {
        var grounding = mock(com.walpro.autobuilder.agent.evaluation.CriteriaGroundingService.class);
        when(grounding.classifyGrounded(any(), anyString(), any())).thenAnswer(i -> {
            java.util.Map<Integer, Boolean> out = new java.util.HashMap<>();
            for (int n = 1; n <= i.<List<String>>getArgument(2).size(); n++) out.put(n, i.<String>getArgument(1).contains(INTENT));
            return out;
        });
        com.walpro.autobuilder.testsupport.Commands.of(goals).setCriteriaGroundingService(grounding);
        ProjectInputService.Report r = bring();

        service.keep(r.inputId(), "operator");

        GoalView landed = intentGoal(r.inputId());
        assertThat(landed.getAcceptanceCriteria()).isNotEmpty();
        assertThat(landed.getPlanning().criteriaBinding().values()).isNotEmpty().containsOnly("SPEC");
        assertThat(landed.getOrigin()).isEqualTo(com.walpro.autobuilder.run.goal.SubgoalOrigin.REQUIRED);
    }

    /** T1-IJ: an import whose landing fails waits again, instead of counting as kept with no goal for it. */
    @Test
    void anImportWhoseLandingFailsIsPendingAgain() throws IOException {
        ProjectInputService.Report r = bring();
        files.writeFile("meta/inputs/" + r.inputId() + "/landing.json", "not json");

        assertThatThrownBy(() -> service.keep(r.inputId(), "operator")).isInstanceOf(IllegalStateException.class);

        var purpose = com.walpro.autobuilder.testsupport.Purpose.of(goals);
        assertThat(purpose.pendingImports()).singleElement().satisfies(e -> assertThat(e.inputId()).isEqualTo(r.inputId()));
        assertThat(purpose.specification()).doesNotContain(INTENT);
    }

    @Test
    void whatTheMergedTreeDoesNotSatisfyStaysAsWork_andIsNotLeftToABootSideEffect() throws IOException {
        when(verifier.verifyWithTestRun(anyString(), any(), any())).thenAnswer(i -> {
            List<String> asked = i.getArgument(1);
            java.util.Map<Integer, Boolean> out = new java.util.HashMap<>();
            for (int n = 0; n < asked.size(); n++) out.put(n + 1, !asked.get(n).equals("Knot is final"));
            return out;
        });
        ProjectInputService.Report r = bring();

        assertThat(r.unmet()).containsExactly("Knot is final");
        assertThat(r.byModel()).isGreaterThan(0);
        service.keep(r.inputId(), "operator");
        GoalView landed = intentGoal(r.inputId());
        // T4-EG: the import's root is not copied; what it asked goes onto the intent goal -- unmet as work, met as banked
        @SuppressWarnings("unchecked")
        List<Object> criteria = (List<Object>) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(landed).get("acceptanceCriteria");
        assertThat(criteria).contains("Knot is final", "Knot exists");
        assertThat(goals.getCriteriaPassStatus(landed)).containsEntry(criteria.indexOf("Knot exists") + 1, true)
                .doesNotContainEntry(criteria.indexOf("Knot is final") + 1, true);
    }

    /** T4-EG: a cancelled import leaves nothing; the ledger keeps the record of it. */
    @Test
    void aCancelledImportLeavesNothing_theLedgerKeepsIt() throws IOException {
        seedLine();
        differs(TURNS, true);
        ProjectInputService.Report r = bring();

        service.cancel(r.inputId(), "operator");

        assertThat(base.resolve("output/src/main/java/org/knot/Knot.java")).doesNotExist();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().entries()).hasSize(2);
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("A coil has at most 3 turns.")
                .doesNotContain("the turn limit: at most 9 turns", "A knot holds.");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).specification()).isEqualTo(SEED);
        assertThat(goals.getAllGoals()).as("a pending import never entered the goal tree")
                .noneMatch(g -> g.getMetadata() != null && r.inputId().equals(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g).get("inputId")));
        assertThat(goals.getRootGoal().getStatus()).as("a finished project stays finished").isEqualTo(GoalStatus.COMPLETED);
        assertThat(goals.getAllGoals()).as("nothing was built on it, so there is nothing to repair")
                .noneMatch(g -> g.getDescription().startsWith("The project builds and works without"));
        assertThat(new ProtectedPaths(files).isProtected("src/test/java/org/knot/KnotTest.java")).isFalse();
        assertThat(manifest.changes()).hasValueSatisfying(c -> assertThat(c.removed()).isEmpty());
    }

    /**
     * T4-EI: the import rewrote two of the project's own files -- its build gained the input's dependency, and a file
     * both had was decided for the input. Cancelled, both are as they were (before: neither came back).
     */
    @Test
    void aCancelledImportRestoresTheProjectFilesItRewrote() throws IOException {
        String pom = Files.readString(base.resolve("output/pom.xml"));
        write(brought.resolve("output/pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>k</groupId><artifactId>knot</artifactId>"
                + "<version>1</version><dependencies><dependency><groupId>org.rope</groupId><artifactId>rope</artifactId>"
                + "<version>2</version></dependency></dependencies></project>");
        String coil = Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"));
        write(brought.resolve("output/src/main/java/org/warp/Coil.java"), "package org.warp;\npublic class Coil { int turns; }\n");
        ProjectInputService.Report r = bring();
        assertThat(Files.readString(base.resolve("output/pom.xml"))).contains("org.rope");
        String held = com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts().stream().filter(e -> e.heldPath() != null).findFirst().orElseThrow().id();
        service.decide(held, com.walpro.autobuilder.run.goal.InputEvent.FOR_INPUT, "operator");
        assertThat(Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"))).contains("turns");

        service.cancel(r.inputId(), "operator");

        assertThat(Files.readString(base.resolve("output/pom.xml"))).isEqualTo(pom);
        assertThat(Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"))).isEqualTo(coil);
    }

    /**
     * T4-MH slice 16: with the project journal on (the default since 2026-12-04) an import was refused outright. Now the
     * landing, a held file decided for the input, and the cancellation each publish through the fence, without a build
     * (the operator's keep decides an import), and the journal ends holding exactly the files on disk.
     */
    @Test
    void withTheJournalOn_anImportLandsIsDecidedAndCancelsThroughThePublisher() throws IOException {
        var journaled = new com.walpro.autobuilder.adapter.JournaledPublisherFixture(files, goals.getRootGoal());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "kernelPublisher", journaled.publisher);
        String pom = Files.readString(base.resolve("output/pom.xml"));
        String coil = Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"));
        write(brought.resolve("output/pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>k</groupId><artifactId>knot</artifactId>"
                + "<version>1</version><dependencies><dependency><groupId>org.rope</groupId><artifactId>rope</artifactId>"
                + "<version>2</version></dependency></dependencies></project>");
        write(brought.resolve("output/src/main/java/org/warp/Coil.java"), "package org.warp;\npublic class Coil { int turns; }\n");

        ProjectInputService.Report r = bring();
        assertThat(base.resolve("output/src/main/java/org/knot/Knot.java")).exists();
        assertThat(Files.readString(base.resolve("output/pom.xml"))).contains("org.rope");
        String held = com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts().stream().filter(e -> e.heldPath() != null).findFirst().orElseThrow().id();
        service.decide(held, com.walpro.autobuilder.run.goal.InputEvent.FOR_INPUT, "operator");
        assertThat(Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"))).contains("turns");
        service.cancel(r.inputId(), "operator");

        assertThat(base.resolve("output/src/main/java/org/knot/Knot.java")).doesNotExist();
        assertThat(Files.readString(base.resolve("output/pom.xml"))).isEqualTo(pom);
        assertThat(Files.readString(base.resolve("output/src/main/java/org/warp/Coil.java"))).isEqualTo(coil);
        assertThat(journaled.integrations()).as("landing, decision, cancellation")
                .containsExactly(com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus.VERIFIED,
                        com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus.VERIFIED,
                        com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus.VERIFIED);
        assertThat(journaled.published()).isEqualTo(com.walpro.autobuilder.build.CompileProbeWorkspace.inputDigests(
                base.resolve("output"), com.walpro.autobuilder.build.TestBuildToolRegistry.classifier()));
    }

    /** T4-EG: a kept import is the project -- it cannot be taken out (user: taking out was for the pending stage only). */
    @Test
    void aKeptImportCannotBeTakenOut() throws IOException {
        ProjectInputService.Report r = bring();
        service.keep(r.inputId(), "operator");

        assertThatThrownBy(() -> service.cancel(r.inputId(), "operator")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rewind");
        assertThat(base.resolve("output/src/main/java/org/knot/Knot.java")).exists();
    }

    @Test
    void aCancelledImportsOpenConflictsWaitForNobody_andTheSeedCannotBeCancelled() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = bring();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).hasSize(1);

        service.cancel(r.inputId(), "operator");

        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).isEmpty();
        String seed = com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().seed().id();
        assertThatThrownBy(() -> service.cancel(seed, "operator")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.cancel(r.inputId(), "operator")).isInstanceOf(IllegalArgumentException.class);
    }

    /** T4-EC slice 7: a half-made change is not landed over. */
    @Test
    void workUnderWayFinishesFirst() throws IOException {
        Commands.of(goals).addSubGoal("under-way", "Wind the coil", true);

        ProjectInputService.Report r = bring();
        service.keep(r.inputId(), "operator");

        assertThat(goals.getCurrentSubGoal().getId()).isEqualTo("under-way");
        assertThat(intentGoal(r.inputId()).getStatus()).isEqualTo(GoalStatus.ACTIVE);
    }

    @Test
    void theInputsFilesAreNotTheLoopsChanges_andWhilePendingItsTestsAreProtected() throws IOException {
        ProjectInputService.Report r = bring();

        assertThat(manifest.changes()).hasValueSatisfying(c -> assertThat(c.changedOrAdded()).isEmpty());
        assertThat(new ProtectedPaths(files).isProtected("src/test/java/org/knot/KnotTest.java")).isTrue();
        assertThat(new ProtectedPaths(files).isProtected("src/main/java/org/knot/Knot.java")).isFalse();

        service.keep(r.inputId(), "operator");
        assertThat(new ProtectedPaths(files).isProtected("src/test/java/org/knot/KnotTest.java"))
                .as("T4-EG: kept, its tests are the project's tests").isFalse();
    }

    /**
     * field118: the loop turned a third party's public constructor into a private factory, breaking its own tests --
     * what a PENDING input declares is kept. T4-EG: once kept it is the project's code (field, 2026-11-05: an imported
     * controller's message could not change to meet a test, and the run spent half an hour on one letter).
     */
    @Test
    void whatAPendingInputDeclaresIsKept_aKeptOneIsTheProjectsToChange() throws IOException {
        write(brought.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\npublic class Knot {\n    public Knot(int n) { }\n}\n");
        ProjectInputService.Report r = bring();
        String path = "src/main/java/org/knot/Knot.java";
        String rewritten = "package org.knot;\npublic class Knot {\n    private Knot(int n) { }\n    public static Knot of(int n) { return new Knot(n); }\n}\n";

        assertThat(new ProtectedPaths(files).preserve("evolution", path, rewritten)).contains("public Knot(int n)").contains("of(int n)");

        service.keep(r.inputId(), "operator");
        assertThat(new ProtectedPaths(files).preserve("evolution", path, rewritten)).isEqualTo(rewritten);
    }

    @Test
    void thereIsNothingToBringItIntoBeforeAProjectExists_andAnInputNeedsAnIntent() throws Exception {
        assertThatThrownBy(() -> service.bring(new ProjectInputService.Request("knots", "r", brought, " ", "operator", false)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void differs(InputComparison.Difference d, boolean settled) {
        when(comparison.sameConcept(anyString(), any(), anyString())).thenReturn(List.of("Coil"));
        when(comparison.differences(anyString(), anyString(), anyString())).thenReturn(List.of(d));
        when(comparison.settledByIntent(anyString(), any())).thenReturn(settled);
        when(comparison.stating(any(), any())).thenReturn(List.of("A coil has at most 3 turns."));
    }

    private void seedLine() throws IOException {
        files.writeFile(com.walpro.autobuilder.run.goal.SeedObligationsFile.PATH,
                com.walpro.autobuilder.run.goal.SeedObligationsFile.render(SEED, List.of("A coil has at most 3 turns.")));
    }

    private static final InputComparison.Difference TURNS = new InputComparison.Difference("the turn limit", "at most 3 turns", "at most 9 turns");

    @Test
    void aDifferenceTheIntentSettlesIsACorrection_theOldLineStopsCounting_andTheNewRuleIsARequirement() throws IOException {
        seedLine();
        differs(TURNS, true);

        ProjectInputService.Report r = bring();

        assertThat(r.corrections()).containsExactly("the turn limit");
        assertThat(r.conflicts()).isEmpty();
        service.keep(r.inputId(), "operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).doesNotContain("A coil has at most 3 turns.")
                .contains("the turn limit: at most 9 turns");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).specification()).contains("the turn limit: at most 9 turns (this replaces: at most 3 turns)")
                .doesNotContain("---");
    }

    @Test
    void aDifferenceNothingSettlesIsHeld_andADecisionForTheInputReplacesTheRuleAndBecomesWork() throws IOException {
        seedLine();
        differs(TURNS, false);

        ProjectInputService.Report r = bring();

        assertThat(r.conflicts()).singleElement().satisfies(c -> assertThat(c.subject()).isEqualTo("the turn limit"));
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).as("still the receiving rule while open").contains("A coil has at most 3 turns.");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).hasSize(1);

        var decided = service.decide(r.conflicts().get(0).id(), "input", "operator");

        assertThat(decided.status()).isEqualTo("decided");
        assertThat(decided.by()).isEqualTo("operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).as("decided, but not yet the project's")
                .contains("A coil has at most 3 turns.");
        service.keep(r.inputId(), "operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).doesNotContain("A coil has at most 3 turns.")
                .contains("the turn limit: at most 9 turns");
        assertThat(goals.getAllGoals()).anyMatch(g -> g.getDescription().startsWith("the turn limit") && g.getStatus() == GoalStatus.ACTIVE);
    }

    /** field120: decided for 200 characters, and closure went on demanding the 120 the project's goals had banked. */
    @Test
    void aDecidedRuleReachesTheCriteriaBankedOnTheProjectsGoalsToo() throws IOException {
        Commands.of(goals).addSubGoal("done", "Limit the turns", false);
        Commands.of(goals).setAcceptanceCriteria("done", List.of("A coil of 4 turns is refused."));
        differs(TURNS, false);
        org.mockito.ArgumentCaptor<List<String>> asked = org.mockito.ArgumentCaptor.forClass(List.class);
        when(comparison.stating(asked.capture(), any())).thenReturn(List.of("A coil of 4 turns is refused."));

        ProjectInputService.Report r = bring();
        service.decide(r.conflicts().get(0).id(), "input", "operator");
        service.keep(r.inputId(), "operator");

        assertThat(asked.getValue()).contains("A coil of 4 turns is refused.");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).linesOut()).contains("A coil of 4 turns is refused.");
    }

    /**
     * T4-EY: a decision says whose words it is. An own resolution taken from the model unedited is the model's; one the
     * operator wrote, or a side the operator chose, is theirs; a caller that does not say leaves it unrecorded.
     */
    @Test
    void aDecisionRecordsWhetherItIsTheModelsSuggestionOrTheOperatorsOwn() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();

        var decided = service.decide(id, "own", "operator (home screen)", "at most 5 turns", true);

        assertThat(decided.suggested()).isTrue();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).event(id).suggested()).isTrue();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).event(id).by()).isEqualTo("operator (home screen)");
    }

    @Test
    void aSideChosenByTheOperatorIsTheirs() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();

        assertThat(service.decide(id, "receiving", "operator", null, false).suggested()).isFalse();
    }

    @Test
    void aCallerThatDoesNotSayWhoseWordsLeavesItUnrecorded() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();

        assertThat(service.decide(id, "receiving", "operator").suggested()).isNull();
    }

    /**
     * T4-EY step 2, Edit: a decision of a pending import opened again. What it added is taken back -- its line among the
     * input's requirements and in the import's work -- the conflict is open as raised, the ledger keeps the decision as
     * history, and it can be decided anew.
     */
    @Test
    void aReopenedDecisionTakesBackWhatItAdded_staysInTheLedger_andCanBeDecidedAnew() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = bring();
        String id = r.conflicts().get(0).id();
        var input = com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().entries().stream().filter(e -> e.id().equals(r.inputId())).findFirst().orElseThrow();
        Path obligations = base.resolve(com.walpro.autobuilder.testsupport.Purpose.of(goals).obligationsPath(input));
        Path work = base.resolve("meta/inputs/" + r.inputId() + "/work.txt");

        service.decide(id, "own", "operator (home screen)", "at most 5 turns", true);
        assertThat(Files.readString(obligations)).contains("the turn limit: at most 5 turns");
        assertThat(Files.readString(work)).contains("the turn limit: at most 5 turns");

        var reopened = service.reopen(id, "operator (home screen)");

        assertThat(reopened.open()).isTrue();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).extracting(e -> e.id()).containsExactly(id);
        assertThat(Files.readString(obligations)).doesNotContain("at most 5 turns");
        assertThat(Files.readString(work)).doesNotContain("at most 5 turns");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).ledger().events()).filteredOn(e -> "reopened".equals(e.kind())).singleElement()
                .satisfies(h -> {
                    assertThat(h.resolution()).isEqualTo("at most 5 turns");
                    assertThat(h.suggested()).isTrue();
                    assertThat(h.by()).contains("reopened by operator (home screen)");
                });
        assertThatThrownBy(() -> service.keep(r.inputId(), "operator")).as("open again, so not keepable")
                .isInstanceOf(IllegalArgumentException.class);

        service.decide(id, "own", "operator (home screen)", "at most 7 turns", false);
        assertThat(Files.readString(work)).contains("the turn limit: at most 7 turns").doesNotContain("at most 5 turns");
    }

    @Test
    void onlyADecidedLineOfAPendingImportIsReopened() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = bring();
        String id = r.conflicts().get(0).id();

        assertThatThrownBy(() -> service.reopen(id, "operator")).as("still open").isInstanceOf(IllegalArgumentException.class);
        service.decide(id, "input", "operator");
        service.keep(r.inputId(), "operator");
        assertThatThrownBy(() -> service.reopen(id, "operator")).as("kept: changed by a new decision, later")
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("pending");
    }

    @Test
    void aDecisionForTheReceivingProjectChangesNothing_andAConflictIsDecidedOnce() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();

        service.decide(id, "receiving", "operator");

        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("A coil has at most 3 turns.");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).specification()).doesNotContain("decided:");
        assertThatThrownBy(() -> service.decide(id, "input", "operator")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.decide(id, "either", "operator")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCarriedClaimThatCannotBeTrueHereIsHeldOutOfTheRequirementsAndOutOfTheWork() throws IOException {
        when(comparison.contradicts(anyString(), anyString(), org.mockito.ArgumentMatchers.eq("Knot is final"))).thenReturn(true);
        when(verifier.verifyWithTestRun(anyString(), any(), any())).thenAnswer(i -> {
            List<String> asked = i.getArgument(1);
            java.util.Map<Integer, Boolean> out = new java.util.HashMap<>();
            for (int n = 0; n < asked.size(); n++) out.put(n + 1, !asked.get(n).equals("Knot is final"));
            return out;
        });
        write(brought.resolve("bootstrap/seed.obligations.txt"), com.walpro.autobuilder.run.goal.SeedObligationsFile.render("Tie knots.",
                List.of("A knot holds.", "Knot is final")));

        ProjectInputService.Report r = bring();

        assertThat(r.conflicts()).singleElement().satisfies(c -> assertThat(c.heldLine()).isEqualTo("Knot is final"));
        assertThat(r.unmet()).as("not work to do").isEmpty();
        assertThat(r.met()).as("every criterion but the claim").isEqualTo(r.criteria() - 1);
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).as("pending, none of it counts yet")
                .doesNotContain("Knot is final", "A knot holds.");

        service.decide(r.conflicts().get(0).id(), "input", "operator");
        service.keep(r.inputId(), "operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).as("decided to stand").contains("Knot is final", "A knot holds.");
    }

    @Test
    void aFileBothHaveIsHeld_theReceivingOneStays_untilADecisionForTheInputPutsItsCopyInPlace() throws IOException {
        write(base.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\nclass Ours { }\n");
        ProjectInputService.Report r = bring();

        assertThat(r.conflicts()).singleElement().satisfies(c -> assertThat(c.subject()).endsWith("org/knot/Knot.java"));
        assertThat(Files.readString(base.resolve("output/src/main/java/org/knot/Knot.java"))).contains("Ours");

        service.decide(r.conflicts().get(0).id(), "input", "operator");
        assertThat(Files.readString(base.resolve("output/src/main/java/org/knot/Knot.java"))).contains("public class Knot");
    }

    @Test
    void aLandingShowsEachSideWithWhatItRefersTo() throws IOException {
        write(brought.resolve("output/src/main/java/org/knot/Rope.java"), "package org.knot;\npublic class Rope { Knot knot; }\n");
        when(comparison.sameConcept(anyString(), any(), org.mockito.ArgumentMatchers.contains("class Rope"))).thenReturn(List.of("Coil"));
        org.mockito.ArgumentCaptor<String> other = org.mockito.ArgumentCaptor.forClass(String.class);
        when(comparison.differences(anyString(), anyString(), other.capture())).thenReturn(List.of());

        bring();

        assertThat(other.getValue()).contains("class Rope").contains("class Knot");
    }

    /** T4-ED: neither side as it is -- the operator's own rule replaces the receiving one and becomes work. */
    @Test
    void aDifferenceDecidedInTheOperatorsOwnWords_replacesTheRuleAndBecomesWork() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = bring();
        String id = r.conflicts().get(0).id();

        when(comparison.contradicting(org.mockito.ArgumentMatchers.eq(InputComparison.RECEIVING), any(), anyString(), org.mockito.ArgumentMatchers.eq("at most 5 turns")))
                .thenReturn(List.of("A coil has at most 3 turns."));
        assertThatThrownBy(() -> service.decide(id, "own", "operator", " ")).isInstanceOf(IllegalArgumentException.class);
        var decided = service.decide(id, "own", "operator", "at most 5 turns");
        service.keep(r.inputId(), "operator");

        assertThat(decided.decision()).isEqualTo("own");
        assertThat(decided.resolution()).isEqualTo("at most 5 turns");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).doesNotContain("A coil has at most 3 turns.")
                .contains("the turn limit: at most 5 turns").doesNotContain("the turn limit: at most 9 turns");
        assertThat(goals.getAllGoals()).anyMatch(g -> g.getDescription().startsWith("the turn limit: at most 5")
                && g.getStatus() == GoalStatus.ACTIVE);
    }

    /**
     * T1-GQ (data/gradient, 2026-11-13): "remove the menu bar" decided, and the brought project's "The menu includes an
     * option to specify a username." went on refusing closure. A decision for the receiving project retires the input's
     * lines for the rule it rejected -- from its obligations and from the criteria of the goals it brings.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aDecisionForTheReceivingProject_retiresTheInputsLinesForTheRuleItRejected() throws IOException {
        seedLine();
        write(brought.resolve("bootstrap/seed.obligations.txt"), com.walpro.autobuilder.run.goal.SeedObligationsFile.render("Tie knots.",
                List.of("A knot holds.", "A coil may have 9 turns.")));
        differs(TURNS, false);
        org.mockito.ArgumentCaptor<List<String>> asked = org.mockito.ArgumentCaptor.forClass(List.class);
        when(comparison.contradicting(org.mockito.ArgumentMatchers.eq(InputComparison.BROUGHT), asked.capture(), org.mockito.ArgumentMatchers.eq("the turn limit"),
                org.mockito.ArgumentMatchers.eq("at most 3 turns"))).thenReturn(List.of("A coil may have 9 turns.", "Knot is final"));
        ProjectInputService.Report r = bring();

        var decided = service.decide(r.conflicts().get(0).id(), "receiving", "operator");

        assertThat(asked.getValue()).as("the input's obligations and the brought tree's criteria")
                .contains("A knot holds.", "A coil may have 9 turns.", "Knot exists", "Knot is final");
        assertThat(decided.replaces()).containsExactly("A coil may have 9 turns.", "Knot is final");
        service.keep(r.inputId(), "operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).linesOut()).contains("A coil may have 9 turns.", "Knot is final");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("A coil has at most 3 turns.", "A knot holds.")
                .doesNotContain("A coil may have 9 turns.");
    }

    /** T1-GQ: the operator's own resolution retires both sides' lines it does not keep, never another decision's line. */
    @Test
    @SuppressWarnings("unchecked")
    void anOwnResolution_retiresTheInputsLinesItDoesNotKeep_butNeverAnotherDecisionsLine() throws IOException {
        seedLine();
        write(brought.resolve("bootstrap/seed.obligations.txt"), com.walpro.autobuilder.run.goal.SeedObligationsFile.render("Tie knots.",
                List.of("A knot holds.", "A coil may have 9 turns.")));
        InputComparison.Difference colour = new InputComparison.Difference("the rope colour", "red", "blue");
        when(comparison.sameConcept(anyString(), any(), anyString())).thenReturn(List.of("Coil"));
        when(comparison.differences(anyString(), anyString(), anyString())).thenReturn(List.of(TURNS, colour));
        when(comparison.contradicting(org.mockito.ArgumentMatchers.eq(InputComparison.RECEIVING), any(), anyString(), anyString()))
                .thenReturn(List.of("A coil has at most 3 turns."));
        org.mockito.ArgumentCaptor<List<String>> asked = org.mockito.ArgumentCaptor.forClass(List.class);
        when(comparison.contradicting(org.mockito.ArgumentMatchers.eq(InputComparison.BROUGHT), asked.capture(), anyString(), anyString()))
                .thenReturn(List.of("A coil may have 9 turns."));
        ProjectInputService.Report r = bring();
        String turns = r.conflicts().stream().filter(c -> c.subject().equals("the turn limit")).findFirst().orElseThrow().id();
        String rope = r.conflicts().stream().filter(c -> c.subject().equals("the rope colour")).findFirst().orElseThrow().id();

        var first = service.decide(turns, "own", "operator", "at most 5 turns");
        service.decide(rope, "own", "operator", "green");

        assertThat(first.replaces()).as("the receiving rule and the input's line, once each")
                .containsExactly("A coil has at most 3 turns.", "A coil may have 9 turns.");
        assertThat(asked.getValue()).as("the second decision is not offered the first one's line")
                .doesNotContain("the turn limit: at most 5 turns").contains("A knot holds.");
        service.keep(r.inputId(), "operator");
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("the turn limit: at most 5 turns", "A knot holds.")
                .doesNotContain("A coil may have 9 turns.", "A coil has at most 3 turns.");
    }

    /**
     * T1-GR (data/gradient, 2026-11-13 and 11-16): "random flowers overlaid on a radial rainbow gradient" kept the gradient,
     * and the receiving project's four gradient lines were retired all the same -- "which lines state the receiving rule?"
     * never asked whether the resolution keeps it. An own resolution asks the receiving side what cannot hold beside it.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anOwnResolutionThatKeepsTheReceivingRule_retiresNoneOfItsLines() throws IOException {
        seedLine();
        differs(TURNS, false);
        org.mockito.ArgumentCaptor<List<String>> asked = org.mockito.ArgumentCaptor.forClass(List.class);
        when(comparison.contradicting(org.mockito.ArgumentMatchers.eq(InputComparison.RECEIVING), asked.capture(), anyString(), anyString())).thenReturn(List.of());
        ProjectInputService.Report r = bring();

        var decided = service.decide(r.conflicts().get(0).id(), "own", "operator", "at most 3 turns, and 9 for a knotted coil");
        service.keep(r.inputId(), "operator");

        assertThat(asked.getValue()).as("the receiving project's lines are what it is asked of").contains("A coil has at most 3 turns.");
        assertThat(decided.replaces()).isEmpty();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).contains("A coil has at most 3 turns.");
        org.mockito.Mockito.verify(comparison, org.mockito.Mockito.never()).stating(any(), any());
    }

    @Test
    void mergingAFileBothHave_keepsTheReceivingFileAndMakesTheMergeWork() throws IOException {
        write(base.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\nclass Ours { }\n");
        ProjectInputService.Report r = bring();

        service.decide(r.conflicts().get(0).id(), "own", "operator", "keep both constructors");

        assertThat(Files.readString(base.resolve("output/src/main/java/org/knot/Knot.java"))).contains("Ours");
        assertThat(goals.getAllGoals()).as("T4-EG: decided work lands with the import, at keep")
                .noneMatch(g -> g.getDescription().startsWith("Merge src/main/java/org/knot/Knot.java"));
        service.keep(r.inputId(), "operator");
        assertThat(goals.getAllGoals()).anyMatch(g -> g.getDescription().startsWith("Merge src/main/java/org/knot/Knot.java")
                && g.getDescription().contains("keep both constructors") && g.getStatus() == GoalStatus.ACTIVE);
    }

    /**
     * T1-GX: an own merge of a file both projects have records which side's file it starts from, and its work item
     * carries the conflict's id -- so where the merged file lands, the decision is read from the record, not its words.
     */
    @Test
    void anOwnMergeOfAFileRecordsItsBase_andItsWorkItemNamesTheConflict() throws IOException {
        write(base.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\nclass Ours { }\n");
        ProjectInputService.Report r = bring();
        String id = r.conflicts().get(0).id();

        assertThatThrownBy(() -> service.decide(id, "own", "operator", "x", null, "sideways"))
                .isInstanceOf(IllegalArgumentException.class);
        var decided = service.decide(id, "own", "operator", "use ours, add what theirs needs", true, "receiving");

        assertThat(decided.base()).isEqualTo("receiving");
        assertThat(decided.mergesOnto("receiving")).isTrue();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).event(id).base()).as("kept in the ledger").isEqualTo("receiving");
        service.keep(r.inputId(), "operator");
        var work = goals.getAllGoals().stream().filter(g -> g.getDescription().startsWith("Merge src/main/java/org/knot/Knot.java"))
                .findFirst().orElseThrow();
        assertThat(work.getDescription()).doesNotContain("conflict:").endsWith("use ours, add what theirs needs");
        assertThat(goals.getGoalMetadataString(work.getId(), com.walpro.autobuilder.goal.GoalWorkingState.CONFLICT_ID)).isEqualTo(id);
    }

    /** T1-GX: a base belongs to an own merge of a file; on a rule's decision there is nothing to start from. */
    @Test
    void aBaseOnARulesDecisionIsNotRecorded() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();
        assertThat(service.decide(id, "own", "operator", "at most 5 turns", false, "receiving").base()).isNull();
    }

    @Test
    void aClaimDecidedInTheOperatorsOwnWords_staysOutAndTheirRequirementTakesItsPlace() throws IOException {
        when(comparison.contradicts(anyString(), anyString(), org.mockito.ArgumentMatchers.eq("Knot is final"))).thenReturn(true);
        when(verifier.verifyWithTestRun(anyString(), any(), any())).thenAnswer(i -> {
            List<String> asked = i.getArgument(1);
            java.util.Map<Integer, Boolean> out = new java.util.HashMap<>();
            for (int n = 0; n < asked.size(); n++) out.put(n + 1, !asked.get(n).equals("Knot is final"));
            return out;
        });
        write(brought.resolve("bootstrap/seed.obligations.txt"), com.walpro.autobuilder.run.goal.SeedObligationsFile.render("Tie knots.",
                List.of("A knot holds.", "Knot is final")));
        ProjectInputService.Report r = bring();

        service.decide(r.conflicts().get(0).id(), "own", "operator", "Knot may be extended by Rope only");
        service.keep(r.inputId(), "operator");

        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).requirements().obligationsOrClauses()).doesNotContain("Knot is final")
                .contains("Knot may be extended by Rope only");
    }

    @Test
    void nothingIsUnderWayOnceAnInputHasLanded_andTheOptionsAskAboutTheOpenConflict() throws IOException {
        seedLine();
        differs(TURNS, false);
        String id = bring().conflicts().get(0).id();

        assertThat(service.progress()).isEmpty();
        when(comparison.options(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(List.of(new InputComparison.Option("at most 5 turns", "a middle ground")));
        assertThat(service.options(id)).extracting(InputComparison.Option::resolution).containsExactly("at most 5 turns");
        org.mockito.Mockito.verify(comparison).options(anyString(), org.mockito.ArgumentMatchers.eq(INTENT),
                org.mockito.ArgumentMatchers.contains("rule"), org.mockito.ArgumentMatchers.eq("the turn limit"),
                org.mockito.ArgumentMatchers.eq("at most 3 turns"), org.mockito.ArgumentMatchers.eq("at most 9 turns"),
                org.mockito.ArgumentMatchers.eq(false));
        service.decide(id, "receiving", "operator");
        assertThatThrownBy(() -> service.options(id)).isInstanceOf(IllegalArgumentException.class);
    }

    /** T4-ED: an import waits to be kept. */
    @Test
    void anImportCanWaitForConfirmation_untilItIsKeptOrTakenBackOut() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = service.bring(new ProjectInputService.Request("knots", "run-k", brought, INTENT, "operator", false));

        assertThat(service.pending()).singleElement().satisfies(p -> {
            assertThat(p.inputId()).isEqualTo(r.inputId());
            assertThat(p.label()).isEqualTo("knots");
            assertThat(p.intent()).isEqualTo(INTENT);
            assertThat(p.newFiles()).isEqualTo(r.placed().size());
            assertThat(p.rulesThatDiffer()).isEqualTo(1);
        });
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).as("a pending import is not a conflict").hasSize(1);

        service.decide(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts().get(0).id(), "receiving", "operator");
        service.keep(r.inputId(), "operator");

        assertThat(service.pending()).isEmpty();
        assertThatThrownBy(() -> service.keep(r.inputId(), "operator")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCancelledImportWaitsForNothing() throws IOException {
        ProjectInputService.Report r = service.bring(new ProjectInputService.Request("knots", "run-k", brought, INTENT, "operator", false));

        service.cancel(r.inputId(), "operator");

        assertThat(service.pending()).isEmpty();
    }

    /** T4-EG: every import lands pending, scripted or not; keeping it is the one way into the project. */
    @Test
    void everyImportLandsPending_andCountsForNothingUntilKept() throws IOException {
        String before = com.walpro.autobuilder.testsupport.Purpose.of(goals).specification();
        ProjectInputService.Report r = bring();

        assertThat(service.pending()).extracting(ProjectInputService.Import::inputId).containsExactly(r.inputId());
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).specification()).as("a pending import is a proposal").isEqualTo(before);
    }

    /** T4-EG: a kept import's goals are the project's goals, and their rules count; a pending one's do not yet. */
    @Test
    void aKeptImportsGoalsStateTheProjectsRules_aPendingOnesDoNot() throws IOException {
        ProjectInputService.Report r = bring();
        List<String> before = com.walpro.autobuilder.testsupport.Purpose.of(goals).statedRules();

        service.keep(r.inputId(), "operator");
        @SuppressWarnings("unchecked")
        List<String> criteria = (List<String>) com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(intentGoal(r.inputId())).get("acceptanceCriteria");
        assertThat(criteria).isNotEmpty();
        assertThat(before).as("pending, it stated nothing").doesNotContainAnyElementsOf(criteria);
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).statedRules()).containsAll(criteria);
    }

    /** T4-EG: the pending stage is where conflicts are settled -- or the import is not continued. */
    @Test
    void anImportIsNotKeptWhileItsConflictsAreOpen() throws IOException {
        seedLine();
        differs(TURNS, false);
        ProjectInputService.Report r = bring();
        assertThat(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts()).hasSize(1);

        assertThatThrownBy(() -> service.keep(r.inputId(), "operator")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("decide its conflicts");

        service.decide(com.walpro.autobuilder.testsupport.Purpose.of(goals).openConflicts().get(0).id(), "receiving", "operator");
        service.keep(r.inputId(), "operator");
        assertThat(service.pending()).isEmpty();
    }

    /** T4-ED: field -- one project brought in three times, 59 open conflicts, most of them repeats. */
    @Test
    void theSameTreeIsNotBroughtInTwice_untilTheFirstIsCancelled() throws IOException {
        ProjectInputService.Report first = bring();

        assertThatThrownBy(this::bring).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already brought in").hasMessageContaining("cancel that import first");

        service.cancel(first.inputId(), "operator");
        assertThat(bring().inputId()).isNotEqualTo(first.inputId());
    }

    /** T4-ED: every import still in, kept or pending -- the home screen's list; a pending one can be cancelled. */
    @Test
    void theImportsListShowsWhatIsStillIn_keptOrPending() throws IOException {
        ProjectInputService.Report kept = bring();
        service.keep(kept.inputId(), "operator");
        write(brought.resolve("output/src/main/java/org/knot/Extra.java"), "package org.knot;\npublic class Extra { }\n");
        ProjectInputService.Report waiting = service.bring(new ProjectInputService.Request("knots-2", "run-k2", brought, INTENT,
                "operator", false));

        assertThat(service.imports()).extracting(ProjectInputService.Import::inputId, ProjectInputService.Import::pending,
                        ProjectInputService.Import::label)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(kept.inputId(), false, "knots"),
                        org.assertj.core.groups.Tuple.tuple(waiting.inputId(), true, "knots-2"));
        assertThat(service.imports().get(0).newFiles()).isEqualTo(kept.placed().size());

        service.cancel(waiting.inputId(), "operator");

        assertThat(service.imports()).extracting(ProjectInputService.Import::inputId).containsExactly(kept.inputId());
    }

    /**
     * T4-ED field: in a project of modules, two inputs with the same artifact id land in one module; the second's file
     * both have is named by its place here ("knots/..."), while the input holds it at its own root. The held copy was
     * looked for under the module name and the import failed.
     */
    @Test
    void inAProjectOfModules_aFileBothHaveIsHeldFromTheInputsOwnPath() throws IOException {
        Files.delete(base.resolve("output/src/main/java/org/warp/Coil.java"));
        write(base.resolve("output/pom.xml"), "<project><modelVersion>4.0.0</modelVersion><groupId>o</groupId><artifactId>all</artifactId>"
                + "<version>1</version><packaging>pom</packaging><modules></modules></project>");
        bring();
        assertThat(base.resolve("output/knots/src/main/java/org/knot/Knot.java")).exists();
        write(brought.resolve("output/src/main/java/org/knot/Knot.java"), "package org.knot;\npublic class Knot { int turns; }\n");

        ProjectInputService.Report second = service.bring(new ProjectInputService.Request("knots", "run-k2", brought, INTENT, "operator", false));

        assertThat(second.conflicts()).anySatisfy(c -> assertThat(c.subject()).isEqualTo("knots/src/main/java/org/knot/Knot.java"));
        String id = second.conflicts().stream().filter(c -> c.heldPath() != null).findFirst().orElseThrow().id();
        service.decide(id, "input", "operator");
        assertThat(Files.readString(base.resolve("output/knots/src/main/java/org/knot/Knot.java"))).contains("int turns");
    }
}
