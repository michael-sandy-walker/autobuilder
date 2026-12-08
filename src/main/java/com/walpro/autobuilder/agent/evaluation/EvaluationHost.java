package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.capability.api.EvaluationCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.protocol.evaluation.EvaluationProtocolContract;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The host's side of evaluation: the candidate and what the loop observed of it, read from the cycle and rendered as
 * the evidence sections of an {@link EvaluationCapability.Request}; the evaluator's answer, read back as the
 * {@link ParsedEvaluation} the evaluation agent weighs. An evaluator never sees the cycle state itself.
 */
@Slf4j
@Component
public class EvaluationHost {

    private final EvaluationCapability evaluator;

    /**
     * T2-FI: a per-file CHARACTER budget for the evaluation prompt, replacing a 150-line cap that
     * was in practice a 4000-character one. Sized against measured fact rather than taste: the four
     * targets' entire Java sources are 8.3k, 15.8k, 8.1k and 7.3k characters, and this applies per
     * CHANGED file, so 40000 leaves every realistic file whole while still bounding a pathological
     * one. The old value cropped `Main.java` -- 7kB -- to roughly its first hundred lines before
     * asking the model to score the mutation.
     */
    @Value("${autobuilder.evaluation.fileContentBudgetChars:40000}")
    private int fileContentMaxLines;

    /** Optional: absent, the evaluator reads source only, as before. */
    @Autowired(required = false)
    @lombok.Setter
    private EvaluationTestEvidence testEvidence;

    public EvaluationHost(EvaluationCapability evaluator) {
        if (!evaluator.descriptor().contracts().contains(EvaluationCapability.CONTRACT)) {
            throw new IllegalArgumentException("Evaluator " + evaluator.descriptor().reference()
                    + " does not answer the evaluation contract " + EvaluationCapability.CONTRACT);
        }
        this.evaluator = evaluator;
    }

    /** The evaluator asked about this cycle's candidate, its answer as the evaluation the agent weighs. */
    public ParsedEvaluation evaluate(CycleContextData context) {
        return evaluationOf(ask(context, brief(context)));
    }

    /** The request for this cycle's evaluation; the joined evidence sections are the model's user prompt. */
    EvaluationCapability.Request brief(CycleContextData context) {
        List<EvaluationCapability.Section> sections = new ArrayList<>();
        sections.add(new EvaluationCapability.Section("work",
                EvaluationProtocolContract.getUserPrompt(context, fileContentMaxLines)));
        if (testEvidence != null) {
            testEvidence.block(context).ifPresent(block -> sections.add(new EvaluationCapability.Section("tests", block)));
        }
        return new EvaluationCapability.Request(
                context.currentSubGoalDescription() != null ? context.currentSubGoalDescription() : context.currentGoalDescription(),
                context.currentSubGoalCriteria() == null ? List.of() : context.currentSubGoalCriteria(),
                sections, context.cycleName());
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<EvaluationCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }

    private EvaluationCapability.Answer ask(CycleContextData context, EvaluationCapability.Request request) {
        var invocation = new ExecutionContext(InvocationId.random(),
                new ExecutionAttemptId(identity("attempt:" + (context.lastAttemptId() == null ? context.cycleName() : context.lastAttemptId()))),
                null, new ActorId(identity("agent:" + evaluator.descriptor().reference())), Instant.MAX,
                new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE));
        return switch (evaluator.execute(request, invocation)) {
            case CapabilityResult.Success<EvaluationCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<EvaluationCapability.Answer> failure ->
                    new EvaluationCapability.Unusable(failure.explanation(), null);
        };
    }

    /** An evaluator's answer as the evaluation the agent weighs; an unusable one rejects the candidate. */
    static ParsedEvaluation evaluationOf(EvaluationCapability.Answer answer) {
        return switch (answer) {
            case EvaluationCapability.Assessment assessment -> new ParsedEvaluation(new EvaluationOutcome(
                    assessment.score(),
                    assessment.acceptance() == null ? null : MutationAcceptanceState.valueOf(assessment.acceptance().name()),
                    assessment.progress() == null ? null : GoalProgressState.valueOf(assessment.progress().name()),
                    assessment.message(), assessment.recommendation()), assessment.criteriaChecks());
            case EvaluationCapability.Unusable unusable -> new ParsedEvaluation(new EvaluationOutcome(
                    null, MutationAcceptanceState.REJECTED, GoalProgressState.NOT_EVALUATED,
                    "LLM response did not follow evaluation protocol."
                            + (unusable.transcript() != null ? "\n" + unusable.transcript() : ""),
                    null), List.of());
        };
    }

    private static UUID identity(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
