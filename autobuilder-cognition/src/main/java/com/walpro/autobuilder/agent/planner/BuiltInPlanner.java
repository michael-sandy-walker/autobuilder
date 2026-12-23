package com.walpro.autobuilder.agent.planner;

import com.walpro.autobuilder.port.ResponseParser;

import com.walpro.autobuilder.port.ModelPort;

import com.walpro.autobuilder.run.evolution.PlannerOutcome;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.protocol.planner.SystemCapabilityManifest;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.util.ClassDigest;
import com.walpro.autobuilder.protocol.planner.PlannerProtocolContract;
import com.walpro.autobuilder.protocol.planner.PlannerResponseParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Autobuilder's own planner: the planning model, asked with the request's evidence sections. It reads nothing of the
 * cycle and changes nothing in the goal tree; what it answers is a {@link PlanningCapability.Answer}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInPlanner implements PlanningCapability {

    private final ModelPort llmClient;
    private final LLMAgentProtocolInvoker llmAgentProtocolInvoker;
    private final SystemCapabilityManifest capabilityManifest;

    private final ResponseParser<PlannerOutcome> parser = new PlannerResponseParser();

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "planner"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInPlanner.class))), "Autobuilder's planning model",
                Set.of(new CapabilityType("autobuilder", "planner", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(LLMAgentProtocolInvoker.mostAsks(false));
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        LLMResponseResult<PlannerOutcome> result = llmAgentProtocolInvoker.callWithValidation(
                llmClient,
                PlannerProtocolContract.systemPrompt(capabilityManifest),
                PlannerHost.prompt(request.evidence()),
                PlannerProtocolContract::isValidResponse,
                parser::parse);
        if (!result.success()) {
            log.warn("PlannerAgent received invalid LLM response. Reason: {}. Content:\n{}",
                    result.failureReason(), result.rawContent() != null ? result.rawContent() : "[null]");
            return success(new Unusable(result.failureReason(), result.rawContent()));
        }
        return success(answerOf(result.outcome(), result.rawContent()));
    }

    /** The parsed reply as an answer: a reply that opened no plan block leaves the plan as it is. */
    static Answer answerOf(PlannerOutcome outcome, String transcript) {
        if (!outcome.updated()) return new NothingToPlan(outcome.message(), transcript);
        Map<String, List<String>> criteria = outcome.goalCriteria() == null ? Map.of() : outcome.goalCriteria();
        return new Plan(
                outcome.newGoals() == null ? List.of() : outcome.newGoals().stream()
                        .map(goal -> new ProposedGoal(goal, criteria.getOrDefault(goal, List.of()))).toList(),
                outcome.goalsToRemove() == null ? List.of() : outcome.goalsToRemove(),
                outcome.reactivateGoalIds() == null ? List.of() : outcome.reactivateGoalIds(),
                outcome.planRationale(), outcome.message(), transcript);
    }

    private static CapabilityResult<Answer> success(Answer answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }
}
