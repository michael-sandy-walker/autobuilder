package com.walpro.autobuilder;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-MN step 4: the boundaries inside and between the modules, checked on the compiled classes. Bytecode sees every
 * reference -- imports, fully qualified uses, constants, lambdas -- so a fully qualified name no longer slips past
 * (the gap the 2026-12-15 review named in the import-based {@code KernelBoundaryTest}). Replaces that test and
 * {@code LayerDependencyTest}. Between modules, Maven already refuses an upward reference at compile time; these
 * rules hold the order of the packages inside each module and the kernel's public contract.
 */
class ArchitectureRulesTest {

    private static final String ROOT = "com.walpro.autobuilder";

    /**
     * Bottom first, grouped by module. Packages in one inner list share a layer and may not depend on each other
     * either way. A new top-level package fails {@link #everyPackageHasALayer} until it is placed here.
     */
    static final List<List<String>> LAYERS = List.of(
            // autobuilder-kernel
            List.of("kernel"),
            // autobuilder-contracts
            List.of("util", "event"),
            List.of("model"),
            List.of("capability"),
            List.of("run"),
            // autobuilder-infrastructure
            List.of("settings"),
            List.of("persistence"),
            List.of("platform"),
            List.of("port"),
            List.of("client"),
            List.of("investigate"),
            List.of("graph"),
            List.of("structure"),
            List.of("build"),
            // autobuilder-cognition
            List.of("protocol"),
            List.of("analysis"),
            List.of("agent"),
            List.of("goal"),
            // autobuilder-application
            List.of("adapter"),
            List.of("core"),
            List.of("roles"),
            List.of("observability"),
            List.of("config"),
            List.of("controller"),
            List.of("tools"),
            List.of("home"));

    /**
     * The kernel's public contract: application code submits its commands and reads its decisions, domain types,
     * events and state. Its handlers, rules and storage stay behind it; only the kernel adapters ({@code adapter},
     * {@code persistence}) and the capability API reach further.
     */
    static final String[] KERNEL_PUBLIC = {
            ROOT + ".kernel.command..", ROOT + ".kernel.decision..", ROOT + ".kernel.domain..",
            ROOT + ".kernel.event..", ROOT + ".kernel.state.."};

    private static JavaClasses production;

    @BeforeAll
    static void importProduction() {
        production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
                .importPackages(ROOT);
    }

    @Test
    void packagesDependOnlyOnLowerLayers() {
        assertThat(violations(layerRules(), production)).as("references to a package in the same or a higher layer")
                .isEmpty();
    }

    @Test
    void theKernelDependsOnTheJdkAlone() {
        assertThat(violations(List.of(kernelRule()), production)).isEmpty();
    }

    @Test
    void applicationCodeUsesOnlyTheKernelsPublicContract() {
        assertThat(violations(List.of(kernelContractRule()), production)).isEmpty();
    }

    @Test
    void theCapabilityApiSeesOnlyKernelDomainTypes() {
        assertThat(violations(List.of(capabilityApiRule()), production)).isEmpty();
    }

    @Test
    void goalsChangeOnlyInTheGoalPackage() {
        assertThat(violations(List.of(goalWriterRule()), production)).isEmpty();
    }

    @Test
    void aGoalChangedOutsideTheGoalPackageIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.controller.GoalChangedOutsideThePlanner.class);
        assertThat(violations(List.of(goalWriterRule()), fixture)).singleElement().asString()
                .contains("GoalChangedOutsideThePlanner").contains("setStatus");
    }

    @Test
    void aGoalsWordingAndStatusChangeOnlyThroughGoalCommands() {
        assertThat(violations(List.of(goalDefinitionWriterRule()), production)).isEmpty();
    }

    @Test
    void aStatusSetOutsideGoalCommandsIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.controller.GoalChangedOutsideThePlanner.class);
        assertThat(violations(List.of(goalDefinitionWriterRule()), fixture)).singleElement().asString()
                .contains("GoalChangedOutsideThePlanner").contains("setStatus");
    }

    /**
     * T4-MD step 6: the classes that only read goals depend on the goal tree, never on the planner that changes goals.
     * Those that also read the specification or the project's purpose through the planner (the requirements view,
     * T4-MK's) are not yet among them.
     */
    @Test
    void goalReadersDependOnTheTreeNotOnTheWriter() {
        assertThat(violations(List.of(goalReaderRule()), production)).isEmpty();
    }

    static final String[] GOAL_READERS = {
            ROOT + ".roles.evolution.CandidateCoordinator",
            ROOT + ".core.build.BuildBlockGate",
            ROOT + ".core.checkpoint.CheckpointService",
            ROOT + ".core.checkpoint.StateFingerprintService",
            ROOT + ".controller.goal.GoalStateEventPublisher",
            ROOT + ".core.engine.ExecutionEligibilityExplainer"};

    static ArchRule goalReaderRule() {
        return noClasses().that().haveFullyQualifiedName(GOAL_READERS[0])
                .or().haveFullyQualifiedName(GOAL_READERS[1]).or().haveFullyQualifiedName(GOAL_READERS[2])
                .or().haveFullyQualifiedName(GOAL_READERS[3]).or().haveFullyQualifiedName(GOAL_READERS[4])
                .or().haveFullyQualifiedName(GOAL_READERS[5])
                .should().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.WorkItemIntake")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.GoalProgression")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.GoalCommands")
                .as("goal readers depend on the goal tree, not on the work intake, the goal progression or the goal commands");
    }

    /**
     * T4-MD step 7: a planner proposes; it cannot change a goal. No planning capability depends on the work intake,
     * the goal progression, the goal commands or the goal tree, or calls into a goal -- what it answers reaches the tree
     * only through the host and the journal's admission.
     */
    @Test
    void aPlannerOnlyProposes() {
        assertThat(violations(List.of(plannerProposesOnlyRule()), production)).isEmpty();
    }

    @Test
    void aPlannerThatClosesAGoalIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.controller.PlannerThatClosesAGoal.class);
        assertThat(violations(List.of(plannerProposesOnlyRule()), fixture)).isNotEmpty()
                .anySatisfy(v -> assertThat(v.toString()).contains("PlannerThatClosesAGoal").contains("GoalProgression"));
    }

    static ArchRule plannerProposesOnlyRule() {
        return noClasses().that().implement(ROOT + ".capability.api.PlanningCapability")
                .should().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.WorkItemIntake")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.GoalProgression")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.GoalCommands")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".goal.GoalTree")
                .orShould().callCodeUnitWhere(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "a member of GoalEntity",
                        call -> call.getTargetOwner().getName().equals(ROOT + ".run.goal.GoalEntity")))
                .as("a planner only proposes");
    }

    @Test
    void everyPackageHasALayer() {
        var placed = LAYERS.stream().flatMap(List::stream).toList();
        var unplaced = production.stream()
                .map(c -> c.getPackageName())
                .filter(p -> p.startsWith(ROOT + "."))
                .map(p -> p.substring(ROOT.length() + 1).split("\\.")[0])
                .distinct()
                .filter(p -> !placed.contains(p))
                .toList();
        assertThat(unplaced).as("top-level packages missing from LAYERS").isEmpty();
    }

    /**
     * The rules catch what the import-based check could not: a fixture in the test sources reaches a kernel handler
     * by its fully qualified name in a method body, with no import.
     */
    @Test
    void aFullyQualifiedReferenceToAKernelInternalIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.controller.KernelInternalReachedByFullName.class);
        assertThat(violations(List.of(kernelContractRule()), fixture)).singleElement().asString()
                .contains("KernelInternalReachedByFullName").contains("kernel.handler");
    }

    /**
     * T4-ME step 4: the engine works from the contracts of a step. It knows neither the cycle's context nor who carries a
     * step out, so what it drives can be replaced without touching it.
     */
    @Test
    void theEngineKnowsNeitherTheCyclesContextNorWhoCarriesOutAStep() {
        assertThat(violations(List.of(engineRule()), production)).isEmpty();
    }

    static ArchRule engineRule() {
        return noClasses().that().haveNameMatching(ROOT.replace(".", "\\.")
                        + "\\.core\\.engine\\.(ExecutionEngine|ExecutionStrategy|Cycle|CyclePlan|Step)(\\$.*)?")
                .should().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".run.CycleContextData")
                .orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".core.lifecycle.StepCoordinator")
                .orShould().dependOnClassesThat().resideInAPackage(ROOT + ".roles..")
                .as("the engine drives steps, not contexts or coordinators");
    }

    /**
     * T4-MF: a strategy proposes. It reads the cycle through its view and holds nothing that changes a goal, the journal
     * or a file; what it wants done it names as a step.
     */
    @Test
    void aStrategyOnlyProposes() {
        assertThat(violations(List.of(strategyRule()), production)).isEmpty();
    }

    @Test
    void aStrategyThatChangesAGoalIsCaught() {
        var fixture = new ClassFileImporter().importClasses(com.walpro.autobuilder.core.engine.StrategyThatChangesAGoal.class);
        assertThat(violations(List.of(strategyRule()), fixture))
                .anySatisfy(v -> assertThat(v.toString()).contains("StrategyThatChangesAGoal").contains("GoalCommands"))
                .anySatisfy(v -> assertThat(v.toString()).contains("StrategyThatChangesAGoal").contains("CycleContextData"));
    }

    /** T4-MF: which strategy runs is configuration; nothing else knows one by name. */
    @Test
    void onlyTheConfigurationNamesAStrategy() {
        var rule = noClasses().that().resideOutsideOfPackages(ROOT + ".config..", ROOT + ".core.engine..")
                .should().dependOnClassesThat().haveNameMatching(
                        ".*\\.(AdaptiveExecutionStrategy|AdaptiveContinuation|WorkflowStrategy)(\\$.*)?");
        assertThat(violations(List.of(rule), production)).isEmpty();
    }

    static ArchRule strategyRule() {
        var rule = noClasses().that().resideInAnyPackage(ROOT + ".core.engine..", ROOT + ".core.deliberation..")
                .should().dependOnClassesThat().haveFullyQualifiedName(ROOT + ".run.CycleContextData")
                .orShould().dependOnClassesThat().resideInAPackage(ROOT + ".kernel..");
        for (String writer : List.of(".goal.GoalCommands", ".goal.GoalProgression", ".goal.WorkItemIntake",
                ".core.build.BuildBlockGate", ".platform.FileService", ".adapter.ProjectKernel")) {
            rule = rule.orShould().dependOnClassesThat().haveFullyQualifiedName(ROOT + writer);
        }
        return rule.as("a strategy reads its view and proposes steps; it changes nothing");
    }

    /**
     * T4-MC step 1: the run's configuration is bound once, in {@code RunSettings}; no other class of the run package
     * ({@code core.service}, where the run's owners live) holds a {@code @Value} setting beside its run state.
     */
    @Test
    void runSettingsAreBoundOnlyInRunSettings() {
        assertThat(violations(runSettingsRules(), production)).isEmpty();
    }

    @Test
    void aSettingBesideTheRunStateIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.core.service.SettingBesideTheRunState.class);
        assertThat(violations(runSettingsRules(), fixture)).hasSize(2)
                .anySatisfy(v -> assertThat(v).contains("SettingBesideTheRunState.limit"))
                .anySatisfy(v -> assertThat(v).contains("SettingBesideTheRunState.<init>"));
    }

    /**
     * T4-MC step 2: one owner starts cycles. The cycle runs only through {@code RunCoordinator} (the scheduler's tick
     * and a requested cycle), under the run lock; nothing else calls {@code CycleCoordinator.run} (step 5c).
     */
    @Test
    void onlyTheRunCoordinatorStartsACycle() {
        assertThat(violations(List.of(cycleStarterRule()), production)).isEmpty();
    }

    @Test
    void aCycleStartedAroundTheCoordinatorIsCaught() {
        var fixture = new ClassFileImporter().importClasses(
                com.walpro.autobuilder.core.service.CycleStartedAroundTheCoordinator.class);
        assertThat(violations(List.of(cycleStarterRule()), fixture)).singleElement().asString()
                .contains("CycleStartedAroundTheCoordinator").contains("CycleCoordinator.run");
    }

    static ArchRule cycleStarterRule() {
        return noClasses().that().doNotHaveFullyQualifiedName(ROOT + ".core.service.RunCoordinator")
                .should().callMethodWhere(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "the cycle's run method",
                        call -> call.getTargetOwner().getName().equals(ROOT + ".core.service.CycleCoordinator")
                                && call.getName().equals("run")))
                .as("only the run coordinator starts a cycle");
    }

    static final String RUN_PACKAGE = ROOT + ".core.service..";
    static final String RUN_SETTINGS = ROOT + ".core.service.RunSettings";

    static List<ArchRule> runSettingsRules() {
        var value = org.springframework.beans.factory.annotation.Value.class;
        return List.of(
                com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields()
                        .that().areDeclaredInClassesThat().resideInAPackage(RUN_PACKAGE)
                        .and().areDeclaredInClassesThat().doNotHaveFullyQualifiedName(RUN_SETTINGS)
                        .should().beAnnotatedWith(value)
                        .as("no field of the run package but RunSettings' holds a @Value setting"),
                com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits()
                        .that().areDeclaredInClassesThat().resideInAPackage(RUN_PACKAGE)
                        .and().areDeclaredInClassesThat().doNotHaveFullyQualifiedName(RUN_SETTINGS)
                        .should(new com.tngtech.archunit.lang.ArchCondition<com.tngtech.archunit.core.domain.JavaCodeUnit>(
                                "take a @Value parameter") {
                            @Override
                            public void check(com.tngtech.archunit.core.domain.JavaCodeUnit unit,
                                              com.tngtech.archunit.lang.ConditionEvents events) {
                                boolean annotated = unit.getParameters().stream().anyMatch(p -> p.isAnnotatedWith(value));
                                events.add(new com.tngtech.archunit.lang.SimpleConditionEvent(unit, annotated,
                                        unit.getFullName() + " takes a @Value parameter"));
                            }
                        })
                        .as("no constructor or method of the run package but RunSettings' takes a @Value setting"));
    }

    static List<ArchRule> layerRules() {
        var rules = new ArrayList<ArchRule>();
        for (int i = 0; i < LAYERS.size(); i++) {
            var notBelow = new ArrayList<String>();
            for (int j = i; j < LAYERS.size(); j++) {
                for (String p : LAYERS.get(j)) notBelow.add(ROOT + "." + p + "..");
            }
            notBelow.add(ROOT);  // the root package (the application class) is above everything
            for (String p : LAYERS.get(i)) {
                var others = notBelow.stream().filter(q -> !q.equals(ROOT + "." + p + "..")).toArray(String[]::new);
                rules.add(noClasses().that().resideInAPackage(ROOT + "." + p + "..")
                        .should().dependOnClassesThat().resideInAnyPackage(others)
                        .as(p + " depends only on lower layers"));
            }
        }
        return rules;
    }

    static ArchRule kernelRule() {
        return noClasses().that().resideInAPackage(ROOT + ".kernel..")
                .should().dependOnClassesThat().resideOutsideOfPackages("java..", ROOT + ".kernel..")
                .as("the kernel depends on the JDK alone");
    }

    static ArchRule kernelContractRule() {
        return noClasses().that().resideOutsideOfPackages(
                        ROOT + ".kernel..", ROOT + ".adapter..", ROOT + ".persistence..", ROOT + ".capability..")
                .should().dependOnClassesThat(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "a kernel class outside its public contract",
                        c -> c.getPackageName().startsWith(ROOT + ".kernel")
                                && !c.getName().equals(ROOT + ".kernel.KernelSubmissionService")
                                && !isPublic(c.getPackageName())))
                .as("application code uses only the kernel's public contract");
    }

    /**
     * T4-MD step 1: readers get a {@code GoalView}; only these call the planner's goal object ({@code GoalEntity})
     * itself -- its setters, its constructor, its mutable metadata map and subgoal list. The list is the goal
     * writers that remain: the goal package (narrowed to one writer by step 2) and the graph store, which loads and
     * mirrors the tree (a projection from step 6).
     */
    static final String[] GOAL_WRITERS = {ROOT + ".goal..", ROOT + ".run.goal.."};
    static final String GOAL_GRAPH_STORE = ROOT + ".graph.goal.Neo4jGoalGraphService";

    static ArchRule goalWriterRule() {
        return noClasses().that().resideOutsideOfPackages(GOAL_WRITERS)
                .and().doNotHaveFullyQualifiedName(GOAL_GRAPH_STORE)
                .should().callCodeUnitWhere(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "a member of GoalEntity",
                        call -> call.getTargetOwner().getName().equals(ROOT + ".run.goal.GoalEntity")))
                .as("goals change only in the goal package");
    }

    /**
     * T4-MD step 2: a goal's definition (wording, criteria, origin, planning) and status are set only by
     * {@code GoalCommands}, after the journal admitted the change, and by {@code GoalEntityMapping}, which puts
     * committed state onto the planner's goal. The graph store sets them when it loads a goal (step 6 makes the tree
     * a projection), and the goal itself when it takes a definition stored in its metadata before 2026-12-16
     * ({@code setMetadata}). The metadata map holds working state only: it refuses a definition key at run time.
     */
    static final java.util.Set<String> GOAL_DEFINITION_SETTERS = java.util.Set.of(
            "setDescription", "setStatus", "setCompleted", "setGivenUp", "setResolution",
            "setAcceptanceCriteria", "setOrigin", "setPlanning", "setMetadata");

    static ArchRule goalDefinitionWriterRule() {
        return noClasses().that().doNotHaveFullyQualifiedName(ROOT + ".goal.GoalCommands")
                .and().doNotHaveFullyQualifiedName(ROOT + ".goal.GoalCommands$Redefinition")
                .and().doNotHaveFullyQualifiedName(ROOT + ".goal.GoalEntityMapping")
                .and().doNotHaveFullyQualifiedName(GOAL_GRAPH_STORE)
                .and().resideOutsideOfPackage(ROOT + ".run.goal..")
                .should().callCodeUnitWhere(com.tngtech.archunit.base.DescribedPredicate.describe(
                        "a definition or status setter of GoalEntity, or the stored form's fixture setter",
                        call -> call.getTargetOwner().getName().equals(ROOT + ".run.goal.GoalEntity")
                                && GOAL_DEFINITION_SETTERS.contains(call.getName())
                                || call.getTargetOwner().getName().equals(ROOT + ".run.goal.LegacyGoalDefinition")
                                && call.getName().equals("put")))
                .as("a goal's definition and status change only through GoalCommands");
    }

    static ArchRule capabilityApiRule() {
        return noClasses().that().resideInAPackage(ROOT + ".capability.api..")
                .should().dependOnClassesThat().resideOutsideOfPackages(
                        "java..", ROOT + ".capability.api..", ROOT + ".kernel.domain..")
                .as("the capability API sees only kernel domain types");
    }

    private static boolean isPublic(String pkg) {
        for (String p : KERNEL_PUBLIC) {
            String base = p.substring(0, p.length() - 2);
            if (pkg.equals(base) || pkg.startsWith(base + ".")) return true;
        }
        return false;
    }

    private static List<String> violations(List<ArchRule> rules, JavaClasses classes) {
        var out = new ArrayList<String>();
        for (ArchRule rule : rules) {
            EvaluationResult result = rule.allowEmptyShould(true).evaluate(classes);
            out.addAll(result.getFailureReport().getDetails());
        }
        return out;
    }
}
