package com.walpro.autobuilder.agent.planner;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.protocol.planner.SystemCapabilityManifest;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.graph.planner.PlannerActionRegistrar;
import com.walpro.autobuilder.graph.planner.PlannerGraphFacade;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.protocol.planner.PlannerProtocolContract;
import com.walpro.autobuilder.protocol.planner.PlannerResponseParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/** T4-ME planner role: the host briefs a planner it can swap, and reads its typed answer back as the outcome. */
@ExtendWith(MockitoExtension.class)
class PlannerHostTest {

    @Mock private PlannerGraphFacade graphFacade;
    @Mock private PlannerActionRegistrar registrar;
    @Mock private SymbolGroundingService groundingService;
    @Mock private SystemCapabilityManifest manifest;

    @BeforeEach
    void setUp() {
        lenient().when(groundingService.refreshGoalAnnotations(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    /** A planner a test writes: it answers with whatever the function gives, and keeps the requests it was asked. */
    private static final class ScriptedPlanner implements PlanningCapability {
        final List<Request> asked = new ArrayList<>();
        final Function<Request, Answer> answer;
        final Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts;

        ScriptedPlanner(Function<Request, Answer> answer) {
            this(answer, Set.of(CONTRACT));
        }

        ScriptedPlanner(Function<Request, Answer> answer,
                        Set<com.walpro.autobuilder.kernel.domain.capability.CapabilityContract> contracts) {
            this.answer = answer;
            this.contracts = contracts;
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "planner"),
                    new CapabilityVersion("1")), "scripted planner",
                    Set.of(new CapabilityType("autobuilder", "planner", 1)), Set.of(), contracts, Set.of());
        }

        @Override
        public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
            asked.add(request);
            return new CapabilityResult.Success<>(answer.apply(request), List.of(), Map.of());
        }
    }

    private PlannerHost host(PlanningCapability planner) {
        return new PlannerHost(graphFacade, registrar, planner, groundingService, manifest, CapabilityRunner.unrecorded());
    }

    private static CycleContextData cycle() {
        return CycleContextData.builder()
                .cycleName("cycle-7")
                .currentGoalId("root-1")
                .currentGoalDescription("Build a library service")
                .currentSubGoalId("sub-1")
                .currentSubGoalDescription("Add the Book entity")
                .build();
    }

    @Test
    void theRequestCarriesTheCyclesPlanningPromptAndNotTheCycle() {
        var planner = new ScriptedPlanner(request -> new PlanningCapability.NothingToPlan("Goal complete.", "Message: Goal complete."));
        CycleContextData context = cycle();

        PlannerOutcome outcome = host(planner).plan(context);

        assertThat(planner.asked).hasSize(1);
        PlanningCapability.Request request = planner.asked.get(0);
        assertThat(request.goal()).isEqualTo("Build a library service");
        assertThat(request.scope()).isEqualTo("Add the Book entity");
        assertThat(request.cycle()).isEqualTo("cycle-7");
        assertThat(request.evidence()).extracting(PlanningCapability.Section::name).containsExactly("work");
        assertThat(PlannerHost.prompt(request.evidence())).isEqualTo(PlannerProtocolContract.getUserPrompt(context));
        assertThat(outcome).isEqualTo(new PlannerOutcome(false, List.of(), List.of(), "Goal complete.", null, null));
    }

    @Test
    void aPlanIsReadBackAsTheOutcomeTheParserGives() {
        String reply = """
                PlanRationale: The entity comes before its repository.
                #SubGoalRemove
                - goal-1234abcd: stale work
                #SubGoalAppend
                - Create the Book entity
                Criteria:
                * Book.java exists
                * Book has a title
                - Create the BookRepository
                #SubGoalReactivate
                - goal-5678ef01
                Message: two subgoals
                """;
        PlannerOutcome parsed = new PlannerResponseParser().parse(reply);
        var planner = new ScriptedPlanner(request -> BuiltInPlanner.answerOf(parsed, reply));

        PlannerOutcome outcome = host(planner).plan(cycle());

        assertThat(outcome).isEqualTo(parsed);
        assertThat(outcome.goalCriteria()).containsOnlyKeys("Create the Book entity");
    }

    @Test
    void anUnusableAnswerIsAnInvalidResponseThatChangesNothing() {
        var planner = new ScriptedPlanner(request -> new PlanningCapability.Unusable("bad format", "raw"));

        PlannerOutcome outcome = host(planner).plan(cycle());

        assertThat(outcome.updated()).isFalse();
        assertThat(outcome.newGoals()).isEmpty();
        assertThat(outcome.message()).isEqualTo("Invalid response: bad format");
    }

    @Test
    void aPlannerThatDoesNotAnswerThePlanningContractIsRefused() {
        var other = new ScriptedPlanner(request -> null, Set.of(com.walpro.autobuilder.capability.api.CandidateCapability.CONTRACT));

        assertThatThrownBy(() -> host(other)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not answer the planning contract");
    }

    @Test
    void aPlannerCannotChangeWhatItWasAskedOrWhatItAnswered() {
        List<PlanningCapability.Section> sections = new ArrayList<>(List.of(new PlanningCapability.Section("work", "x")));
        var request = new PlanningCapability.Request("goal", null, sections, "cycle-1");
        sections.add(new PlanningCapability.Section("late", "y"));
        assertThat(request.evidence()).hasSize(1);
        assertThatThrownBy(() -> request.evidence().add(new PlanningCapability.Section("more", "z")))
                .isInstanceOf(UnsupportedOperationException.class);

        List<String> criteria = new ArrayList<>(List.of("one"));
        var goal = new PlanningCapability.ProposedGoal("g", criteria);
        criteria.add("two");
        var plan = new PlanningCapability.Plan(List.of(goal), List.of(), List.of(), null, null, null);
        assertThat(plan.goals().get(0).criteria()).containsExactly("one");
        assertThatThrownBy(() -> plan.goals().add(goal)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void evolveGraph_registersPlannerActionAndRecordsPlanning() {
        var planner = new ScriptedPlanner(request -> null);
        CycleContextData input = CycleContextData.builder().currentGoalId("root-1").build();
        PlannerOutcome outcome = new PlannerOutcome(false, List.of(), List.of(), "x", null, null);

        host(planner).evolveGraph(input, outcome);

        verify(registrar).registerPlannerAction(eq("PlannerAlpha"), eq(input), eq(outcome));
        verify(graphFacade).recordPlanning(eq(input), eq(outcome));
    }

    @Test
    void thePlannerIsShownTheLastLookAtTheRunningApplication(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output)
            throws Exception {
        var file = output.resolve("src/main/java/LibraryApplication.java");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, "class LibraryApplication {}");
        var looks = new com.walpro.autobuilder.build.ObservedBehaviour();
        looks.lookedAtRunningApplication("it served, and nothing the specification states was refuted.",
                com.walpro.autobuilder.build.ObservedBehaviour.mainDigestOnDisk(output));
        var planner = new ScriptedPlanner(request -> new PlanningCapability.NothingToPlan("done", "Message: done"));
        var host = host(planner);
        host.setObservedBehaviour(looks);

        host.plan(cycle().withOutputPath(output.toString()));

        var sections = planner.asked.get(0).evidence();
        assertThat(sections).extracting(PlanningCapability.Section::name).containsExactly("work", "last-look");
        assertThat(PlannerHost.prompt(sections)).contains("it served, and nothing the specification states was refuted.");
    }
}
