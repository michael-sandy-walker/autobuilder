package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.agent.merge.model.MergeOutcome;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.MergeCapability;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.model.SubgoalMetadata;
import com.walpro.autobuilder.protocol.merge.MergeProtocolContract;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The host's side of merge synthesis: the admitted versions of one file and what the loop observed, rendered as a
 * {@link MergeCapability.Request}; the merger's answer, read back as the {@link MergeOutcome} the merge acts on. A
 * merger never sees the cycle state itself.
 */
@Component
public class MergeHost {

    private final MergeCapability merger;

    public MergeHost(MergeCapability merger) {
        if (!merger.descriptor().contracts().contains(MergeCapability.CONTRACT)) {
            throw new IllegalArgumentException("Merger " + merger.descriptor().reference()
                    + " does not answer the merge contract " + MergeCapability.CONTRACT);
        }
        this.merger = merger;
    }

    /** The merger asked to combine these versions of {@code path}, its answer as the outcome the merge acts on. */
    public MergeOutcome merge(String path, String baseContent, List<FileVariant> variants, CycleContextData context) {
        return outcomeOf(ask(context, brief(path, baseContent, variants, context)), baseContent);
    }

    /** The request for one file's synthesis; the joined evidence sections are the model's user prompt. */
    MergeCapability.Request brief(String path, String baseContent, List<FileVariant> variants, CycleContextData context) {
        return new MergeCapability.Request(path, baseContent == null ? "" : baseContent,
                variants.stream().map(variant -> new MergeCapability.Version(variant.content(), variant.originCycleId(),
                        variant.subgoals() == null ? List.of() : variant.subgoals().stream().map(SubgoalMetadata::description)
                                .filter(Objects::nonNull).sorted().toList(),
                        variant.evaluationScore())).toList(),
                context.currentSubGoalDescription() != null ? context.currentSubGoalDescription() : context.currentGoalDescription(),
                List.of(new MergeCapability.Section("work", MergeProtocolContract.getUserPrompt(path, baseContent, variants, context))),
                context.cycleName());
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<MergeCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }

    private MergeCapability.Answer ask(CycleContextData context, MergeCapability.Request request) {
        var invocation = new ExecutionContext(InvocationId.random(),
                new ExecutionAttemptId(identity("attempt:" + (context.lastAttemptId() == null ? context.cycleName() : context.lastAttemptId()))),
                null, new ActorId(identity("agent:" + merger.descriptor().reference())), Instant.MAX,
                new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE));
        return switch (merger.execute(request, invocation)) {
            case CapabilityResult.Success<MergeCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<MergeCapability.Answer> failure -> new MergeCapability.Unusable(failure.explanation(), null);
        };
    }

    /** A merger's answer as the outcome the merge acts on; an unusable one keeps the base content. */
    static MergeOutcome outcomeOf(MergeCapability.Answer answer, String baseContent) {
        return switch (answer) {
            case MergeCapability.Merged merged -> new MergeOutcome(true, merged.content(), merged.reasoning());
            case MergeCapability.Unusable unusable -> new MergeOutcome(false, baseContent, unusable.reason());
        };
    }

    private static UUID identity(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
