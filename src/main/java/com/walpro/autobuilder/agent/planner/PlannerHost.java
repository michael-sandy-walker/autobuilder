package com.walpro.autobuilder.agent.planner;

import com.walpro.autobuilder.agent.planner.model.PlannerOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.config.SystemCapabilityManifest;
import com.walpro.autobuilder.core.briefing.BriefingSource;
import com.walpro.autobuilder.core.grounding.SymbolGroundingService;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.graph.planner.PlannerActionRegistrar;
import com.walpro.autobuilder.graph.planner.PlannerGraphFacade;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.protocol.PromptTokenBudget;
import com.walpro.autobuilder.protocol.planner.PlannerProtocolContract;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The host's side of planning: what the loop observed, read from the cycle and rendered as the evidence sections of a
 * {@link PlanningCapability.Request}; the planner's answer, read back as the {@link PlannerOutcome} the planner agent
 * acts on; and the graph's record of it. A planner never sees the cycle state itself.
 */
@Slf4j
@Component
public class PlannerHost {

    private final PlannerGraphFacade graphFacade;
    private final PlannerActionRegistrar plannerActionRegistrar;
    private final PlanningCapability planner;
    private final SymbolGroundingService groundingService;
    private final SystemCapabilityManifest capabilityManifest;

    /** T4-EA: the target's briefing, when it carries one; optional in narrow tests. */
    @Autowired(required = false)
    private BriefingSource briefingSource;

    @Autowired(required = false)
    private PromptTokenBudget promptTokenBudget;

    /** T2-FQ (c): the newest look at the running application; optional in narrow tests. */
    @Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.build.ObservedBehaviour observedBehaviour;

    public PlannerHost(PlannerGraphFacade graphFacade, PlannerActionRegistrar plannerActionRegistrar,
                       PlanningCapability planner, SymbolGroundingService groundingService,
                       SystemCapabilityManifest capabilityManifest) {
        if (!planner.descriptor().contracts().contains(PlanningCapability.CONTRACT)) {
            throw new IllegalArgumentException("Planner " + planner.descriptor().reference()
                    + " does not answer the planning contract " + PlanningCapability.CONTRACT);
        }
        this.graphFacade = graphFacade;
        this.plannerActionRegistrar = plannerActionRegistrar;
        this.planner = planner;
        this.groundingService = groundingService;
        this.capabilityManifest = capabilityManifest;
    }

    /** The planner asked about this cycle, its answer as the outcome the planner agent acts on. */
    public PlannerOutcome plan(CycleContextData input) {
        return outcomeOf(ask(input, brief(input)));
    }

    /** The request for this cycle's planning; the joined evidence sections are the model's user prompt. */
    PlanningCapability.Request brief(CycleContextData input) {
        // Refresh [UNDEFINED]/[NOT YET PRESENT] markers in goal descriptions against current
        // output state before rendering the prompt. Markers are baked into the description at
        // creation time; without this refresh, a subgoal targeting a class that has since been
        // created still shows [UNDEFINED] and the planner LLM re-proposes the same build-fix work.
        CycleContextData refreshed = groundingService.refreshGoalAnnotations(input);
        List<PlanningCapability.Section> sections = new ArrayList<>();
        String work = PlannerProtocolContract.getUserPrompt(refreshed);
        sections.add(new PlanningCapability.Section("work", work));
        // T4-EA: what a developer would read before splitting this goal -- the reasons, the design, the code
        // around it -- selected for this goal, as background.
        if (briefingSource != null) {
            int headroom = promptTokenBudget == null ? 8000 : Math.max(0, promptTokenBudget.promptHeadroomTokens()
                    - PromptTokenBudget.estimateTokens(PlannerProtocolContract.systemPrompt(capabilityManifest) + work));
            String briefing = briefingSource.block(BriefingSource.aboutOf(refreshed), headroom);
            if (briefing != null) sections.add(new PlanningCapability.Section("briefing", briefing));
        }
        // T2-FQ (c): what the running application was last seen to do, while the code it describes is the code now.
        if (observedBehaviour != null && refreshed.outputPath() != null) {
            String look = observedBehaviour.lastLookBlock(com.walpro.autobuilder.core.build.ObservedBehaviour
                    .mainDigestOnDisk(java.nio.file.Path.of(refreshed.outputPath())), Instant.now());
            if (look != null) sections.add(new PlanningCapability.Section("last-look", look));
        }
        return new PlanningCapability.Request(refreshed.currentGoalDescription(),
                refreshed.currentSubGoalDescription(), sections, refreshed.cycleName());
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<PlanningCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }

    private PlanningCapability.Answer ask(CycleContextData input, PlanningCapability.Request request) {
        var invocation = new ExecutionContext(InvocationId.random(),
                new ExecutionAttemptId(identity("attempt:" + (input.lastAttemptId() == null ? input.cycleName() : input.lastAttemptId()))),
                null, new ActorId(identity("agent:" + planner.descriptor().reference())), Instant.MAX,
                new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE));
        return switch (planner.execute(request, invocation)) {
            case CapabilityResult.Success<PlanningCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<PlanningCapability.Answer> failure ->
                    new PlanningCapability.Unusable(failure.explanation(), null);
        };
    }

    /** A planner's answer as the outcome the planner agent reads. */
    static PlannerOutcome outcomeOf(PlanningCapability.Answer answer) {
        return switch (answer) {
            case PlanningCapability.Plan plan -> {
                Map<String, List<String>> criteria = new LinkedHashMap<>();
                plan.goals().forEach(goal -> {
                    if (!goal.criteria().isEmpty()) criteria.put(goal.description(), goal.criteria());
                });
                yield new PlannerOutcome(true, plan.goals().stream().map(PlanningCapability.ProposedGoal::description).toList(),
                        plan.removals(), plan.message(), criteria.isEmpty() ? null : criteria, plan.rationale(),
                        plan.reactivations());
            }
            case PlanningCapability.NothingToPlan nothing ->
                    new PlannerOutcome(false, List.of(), List.of(), nothing.message(), null, null);
            case PlanningCapability.Unusable unusable ->
                    new PlannerOutcome(false, List.of(), List.of(), "Invalid response: " + unusable.reason(), null, null);
        };
    }

    public void evolveGraph(CycleContextData input, PlannerOutcome outcome) {
        plannerActionRegistrar.registerPlannerAction("PlannerAlpha", input, outcome);

        graphFacade.recordPlanning(input, outcome);
    }

    private static UUID identity(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
