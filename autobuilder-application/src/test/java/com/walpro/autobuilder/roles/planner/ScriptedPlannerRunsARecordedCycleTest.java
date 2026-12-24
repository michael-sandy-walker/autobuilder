package com.walpro.autobuilder.roles.planner;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.agent.planner.BuiltInPlanner;
import com.walpro.autobuilder.agent.planner.PlannerHost;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.goal.AbandonedGoalQueryService;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.goal.GoalSimilarityService;
import com.walpro.autobuilder.goal.SubgoalAdoption;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.graph.planner.PlannerActionRegistrar;
import com.walpro.autobuilder.graph.planner.PlannerGraphFacade;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.protocol.planner.PlannerResponseParser;
import com.walpro.autobuilder.protocol.planner.SystemCapabilityManifest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.testsupport.PlannerJournals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4-MD step 7: the planner is replaceable. A recorded planning cycle -- the first one of firestarter run
 * 2026-12-17_15-39-02, its model's answer as it came -- runs twice through the same planner agent, adoption and
 * journal: once with Autobuilder's built-in planner (its model answering the recorded words), once with a scripted
 * planner that answers the same plan with no model at all. The goal tree, the journal's definitions and the pointer come
 * out the same: what a planner may do is propose; the lifecycle rules are the host's, whichever planner answered.
 */
class ScriptedPlannerRunsARecordedCycleTest {

    @TempDir Path tempDir;

    private static final String RECORDED = read("t4md/firestarter-first-plan.txt");
    private static final String SEED = "Evolve the Java 21 Spring Boot application into a library book-lending REST API"
            + " with three resource types. Books: POST /books, GET /books, GET /books/{id}.";

    /** A planner that answers from a script: the recorded plan, read once, no model. */
    static final class ScriptedPlanner implements PlanningCapability {
        private final Answer answer;

        ScriptedPlanner(Answer answer) {
            this.answer = answer;
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "scripted-planner"),
                    new CapabilityVersion("1")), "a scripted planner", Set.of(new CapabilityType("autobuilder", "planner", 1)),
                    Set.of(), Set.of(CONTRACT), Set.of());
        }

        @Override
        public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
            return new CapabilityResult.Success<>(answer, List.of(), Map.of());
        }
    }

    @Test
    void theScriptedPlannerLeavesTheSameTreeAsTheBuiltInOne() throws Exception {
        var builtIn = runCycle(new BuiltInPlanner(modelAnswering(RECORDED), new LLMAgentProtocolInvoker(),
                mock(SystemCapabilityManifest.class)));
        var scripted = runCycle(new ScriptedPlanner(planOf(RECORDED)));

        assertThat(builtIn.goals()).as("the recorded plan was adopted").hasSizeGreaterThan(1);
        assertThat(scripted.goals()).isEqualTo(builtIn.goals());
        assertThat(scripted.currentIsSet()).isEqualTo(builtIn.currentIsSet());
    }

    /** The recorded answer as the scripted planner's plan: its subgoals with their criteria, nothing else. */
    private static PlanningCapability.Plan planOf(String recorded) {
        var parsed = new PlannerResponseParser().parse(recorded);
        Map<String, List<String>> criteria = parsed.goalCriteria() == null ? Map.of() : parsed.goalCriteria();
        return new PlanningCapability.Plan(parsed.newGoals().stream()
                .map(goal -> new PlanningCapability.ProposedGoal(goal, criteria.getOrDefault(goal, List.of()))).toList(),
                List.of(), List.of(), parsed.planRationale(), parsed.message(), "scripted");
    }

    /** What a cycle leaves behind, independent of generated ids: each goal's wording, criteria, status and origin. */
    record Outcome(List<String> goals, boolean currentIsSet) {
    }

    private Outcome runCycle(PlanningCapability capability) throws Exception {
        Path dir = Files.createTempDirectory(tempDir, "run");
        FileService files = mock(FileService.class);
        lenient().when(files.resolveSecurePath("meta/GoalStack.json")).thenReturn(dir.resolve("GoalStack.json"));
        GoalFixture planner = PlannerJournals.planner(files, mock(GoalGraphService.class),
                mock(GoalPlannerConfigProperties.class));
        planner.setCurrentCycleContext(CycleContextData.builder().build());
        com.walpro.autobuilder.testsupport.TreeSync.of(planner).load();
        Commands.of(planner).resetInitialGoal("root", SEED);

        SymbolGroundingService grounding = mock(SymbolGroundingService.class);
        lenient().when(grounding.refreshGoalAnnotations(any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(grounding.groundSymbolReferences(anyString(), any())).thenAnswer(inv -> inv.getArgument(0));
        AbandonedGoalQueryService abandoned = mock(AbandonedGoalQueryService.class);
        lenient().when(abandoned.findRelatedAbandonedGoals(anyString())).thenReturn(List.of());
        PlannerHost host = new PlannerHost(mock(PlannerGraphFacade.class), mock(PlannerActionRegistrar.class), capability,
                grounding, mock(SystemCapabilityManifest.class), CapabilityRunner.unrecorded());
        PlanningCoordinator agent = new PlanningCoordinator(host, com.walpro.autobuilder.testsupport.Tree.of(planner), com.walpro.autobuilder.testsupport.Purpose.of(planner), com.walpro.autobuilder.testsupport.Commands.of(planner), com.walpro.autobuilder.testsupport.Progression.of(planner),
                new SubgoalAdoption(com.walpro.autobuilder.testsupport.Tree.of(planner), com.walpro.autobuilder.testsupport.Commands.of(planner), mock(GoalSimilarityService.class)),
                grounding, abandoned);

        agent.carryOut(CycleContextData.builder().cycleName("cycle-1").currentGoalId("root")
                .currentGoalDescription(SEED).build());

        List<String> goals = planner.getAllGoals().stream()
                .sorted(java.util.Comparator.comparing(GoalView::getDescription))
                .map(g -> g.getDescription() + " | " + g.getAcceptanceCriteria() + " | " + g.getStatus() + " | " + g.getOrigin())
                .toList();
        return new Outcome(goals, planner.getCurrentSubGoalId() != null);
    }

    private static ModelPort modelAnswering(String text) {
        ModelPort model = mock(ModelPort.class);
        ChatResponse response = new ChatResponse();
        ChatResponse.Choice choice = new ChatResponse.Choice();
        choice.setMessage(new Message("assistant", text));
        choice.setFinishReason("stop");
        response.setChoices(List.of(choice));
        lenient().when(model.ask(any())).thenReturn(ResponseEntity.ok(response));
        lenient().when(model.ask(any(), any())).thenReturn(ResponseEntity.ok(response));
        return model;
    }

    private static String read(String resource) {
        try (var in = ScriptedPlannerRunsARecordedCycleTest.class.getClassLoader().getResourceAsStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(resource, e);
        }
    }
}
