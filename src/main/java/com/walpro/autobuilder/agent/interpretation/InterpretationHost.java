package com.walpro.autobuilder.agent.interpretation;

import com.walpro.autobuilder.agent.interpretation.model.InterpretationOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.InterpretationCapability;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.graph.core.ArtifactEntity;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.protocol.interpretation.InterpretationProtocolContract;
import com.walpro.autobuilder.protocol.interpretation.InterpretationResponseParser;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The host's side of interpretation: what the cycle did and the graph's recent records, rendered as the evidence
 * sections of an {@link InterpretationCapability.Request}; the interpreter's advice, read back as the
 * {@link InterpretationOutcome} the loop applies, each proposal with the urgency and horizon the host gives it. An
 * interpreter never sees the cycle state itself.
 */
@Component
public class InterpretationHost {

    private final InterpretationCapability interpreter;

    public InterpretationHost(InterpretationCapability interpreter) {
        if (!interpreter.descriptor().contracts().contains(InterpretationCapability.CONTRACT)) {
            throw new IllegalArgumentException("Interpreter " + interpreter.descriptor().reference()
                    + " does not answer the interpretation contract " + InterpretationCapability.CONTRACT);
        }
        this.interpreter = interpreter;
    }

    /** The interpreter asked about this cycle, its advice as the outcome the loop applies. */
    public InterpretationOutcome interpret(CycleContextData context, List<ArtifactEntity> artifacts) {
        return outcomeOf(ask(context, brief(context, artifacts)));
    }

    /** The request for this cycle's interpretation; the joined evidence sections are the model's user prompt. */
    InterpretationCapability.Request brief(CycleContextData context, List<ArtifactEntity> artifacts) {
        return new InterpretationCapability.Request(
                context.currentSubGoalDescription() != null ? context.currentSubGoalDescription() : context.currentGoalDescription(),
                List.of(new InterpretationCapability.Section("work",
                        InterpretationProtocolContract.getUserPrompt(context, artifacts))),
                context.cycleName());
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<InterpretationCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }

    private InterpretationCapability.Answer ask(CycleContextData context, InterpretationCapability.Request request) {
        var invocation = new ExecutionContext(InvocationId.random(),
                new ExecutionAttemptId(identity("attempt:" + (context.lastAttemptId() == null ? context.cycleName() : context.lastAttemptId()))),
                null, new ActorId(identity("agent:" + interpreter.descriptor().reference())), Instant.MAX,
                new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE));
        return switch (interpreter.execute(request, invocation)) {
            case CapabilityResult.Success<InterpretationCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<InterpretationCapability.Answer> failure ->
                    new InterpretationCapability.Unusable(failure.explanation(), null);
        };
    }

    /** An interpreter's answer as the outcome the loop applies; an unusable one changes nothing. */
    static InterpretationOutcome outcomeOf(InterpretationCapability.Answer answer) {
        return switch (answer) {
            case InterpretationCapability.Advice advice -> new InterpretationOutcome(advice.status(), advice.summary(),
                    advice.directives(), advice.proposals().stream()
                            .map(proposal -> InterpretationResponseParser.requestFor(proposal.name())).toList());
            case InterpretationCapability.Unusable unusable -> InterpretationOutcome.noop(
                    "LLM response did not follow interpretation protocol."
                            + (unusable.transcript() != null ? "\n" + unusable.transcript() : ""));
        };
    }

    private static UUID identity(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
