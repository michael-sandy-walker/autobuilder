package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.port.ModelPort;

import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.build.PackageConsolidationService;
import com.walpro.autobuilder.kernel.domain.capability.CandidateWrite;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.client.PromptTokenBudget;
import com.walpro.autobuilder.protocol.evolution.EditHunks;
import com.walpro.autobuilder.protocol.evolution.EvolutionProtocolContract;
import com.walpro.autobuilder.protocol.evolution.EvolutionResponseParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Autobuilder's own candidate provider: the evolution model, asked with the request's evidence sections and held to
 * the files as they are now. It reads nothing of the cycle; what it answers is a {@link CandidateCapability.Answer}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuiltInEvolution implements CandidateCapability {

    private final ModelPort llmClient;
    private final LLMAgentProtocolInvoker llmAgentProtocolInvoker;
    private final PackageConsolidationService packageConsolidationService;
    private final PromptTokenBudget promptTokenBudget;

    private final EvolutionResponseParser parser = new EvolutionResponseParser();

    /** T4-CQ: operator-declared paths no writer may touch; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.build.ProtectedPaths protectedPaths;

    /** T6-T: what the brake holds; optional in narrow tests. */
    @Autowired(required = false)
    private RewriteBrake rewriteBrake;

    /** T4-EE: one question of the run's log, offered on a retry; optional in narrow tests. */
    @Autowired(required = false)
    private com.walpro.autobuilder.investigate.LogConsultation logConsultation;

    /** T4-EI: one question of a capability's source, kept while it is adapted; optional in narrow tests. */
    @Autowired(required = false)
    private ReferenceAnswers referenceConsultation;

    /** The built-in's name in the journal; each build of it is a version of its own. */
    public static final CapabilityId ID = new CapabilityId("autobuilder", "evolution");

    private volatile CapabilityVersion version;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(ID, version()), "Autobuilder's evolution model",
                Set.of(new CapabilityType("autobuilder", "evolution", 1)), Set.of(), Set.of(CONTRACT),
                Set.of(CandidateWrite.ARTIFACT_WRITE));
    }

    /**
     * From the model's own limits: the validated call's asks, a question of the log or a kept source and the
     * investigation that answers it, each as long as one ask may take now.
     */
    @Override
    public java.time.Duration longestInvocation() {
        int asks = LLMAgentProtocolInvoker.mostAsks(true)
                + com.walpro.autobuilder.investigate.LogInvestigator.mostAsks(
                        com.walpro.autobuilder.investigate.LogInvestigator.DEFAULT_PROBES);
        return llmClient.longestAsk().multipliedBy(asks);
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        return answer(request, null);
    }

    /**
     * T4-MO: the same work with the evolution model asked at reasoning effort {@code effort} ({@code null}: the
     * configured one) -- what {@link ReasoningEvolution} offers. Only the evolution call changes; a question of the log
     * or of a kept source is answered as always.
     */
    CapabilityResult<Answer> answer(Request request, String effort) {
        ModelPort model = effort == null ? llmClient : new AtEffort(llmClient, effort);
        String userPrompt = prompt(request.evidence());
        Map<String, String> tree = request.files();
        Path project = request.projectDirectory() == null ? null : Path.of(request.projectDirectory());

        // T4-EE: retrying rejected work, the model may first ask one question of the run's log.
        String logOffer = request.retry() && logConsultation != null ? logConsultation.offerBlock() : null;
        if (logOffer != null) userPrompt = userPrompt + "\n\n" + logOffer;
        // T4-ER: what a kept source already answered stays in front of the work it was asked for.
        if (referenceConsultation != null) {
            String answered = referenceConsultation.answersBlock(Math.max(0, promptTokenBudget.promptHeadroomTokens()
                    - PromptTokenBudget.estimateTokens(userPrompt)) / 2);
            if (answered != null) userPrompt = userPrompt + "\n\n" + answered;
        }
        // T4-EI: adapting a capability whose source was kept, the model may instead ask one question of that source.
        String referenceOffer = referenceConsultation != null ? referenceConsultation.offerBlock() : null;
        if (referenceOffer != null) userPrompt = userPrompt + "\n\n" + referenceOffer;
        Function<String, String> consult = logOffer == null && referenceOffer == null ? null
                : raw -> {
                    String answer = logOffer == null ? null : logConsultation.answer(raw, "evolution", request.cycle(), project);
                    return answer != null || referenceOffer == null ? answer : referenceConsultation.answer(raw, request.cycle());
                };

        LLMResponseResult<EvolutionOutcome> response = llmAgentProtocolInvoker.callWithValidation(
                model,
                EvolutionProtocolContract.getSystemPrompt(),
                userPrompt,
                raw -> EvolutionProtocolContract.isValidResponse(raw)
                        && EditHunks.apply(EvolutionResponseParser.normalizeFileHeaders(raw), tree).problems().isEmpty()
                        && whatItChangesNot(raw, tree, false) == null,
                raw -> parser.parse(raw, tree),
                raw -> {
                    // T4-EB: an edit whose SEARCH text does not occur exactly once is asked again, with where.
                    String format = EvolutionProtocolContract.describeMismatch(raw);
                    if (format != null) return format;
                    List<String> problems = EditHunks.apply(EvolutionResponseParser.normalizeFileHeaders(raw), tree).problems();
                    if (!problems.isEmpty()) return "an edit could not be applied: " + String.join("; ", problems);
                    return whatItChangesNot(raw, tree, true);
                },
                consult
        );

        if (!response.success()) {
            log.warn("EvolutionAgent received invalid LLM response. Reason: {}. Content:\n{}",
                    response.failureReason(), response.rawContent() != null ? response.rawContent() : "[null]");
            return success(new Unusable(response.failureReason(), response.rawContent()));
        }
        EvolutionOutcome outcome = response.outcome();
        if (outcome.noOp()) return success(new NothingToChange(outcome.summary(), outcome.rawResponse()));
        // T4-BL: consolidate fragmenting writes to their type's existing package before
        // anything downstream (graph records, probe, merge) sees the outcome.
        outcome = packageConsolidationService.consolidate(outcome, request.projectDirectory(), request.cycle());
        // T4-CQ: and with every declaration a member-protected file had at adoption kept as it
        // was -- here, before the graph, the probe or the merge sees the outcome.
        outcome = preserveAdopted(outcome);
        return success(new Changes(
                outcome.addedOrChangedFiles() == null ? List.of() : outcome.addedOrChangedFiles().stream()
                        .map(file -> new Write(file.path(), file.content())).toList(),
                outcome.deletedFiles() == null ? List.of() : outcome.deletedFiles(),
                outcome.summary(), outcome.rawResponse()));
    }

    /** The model asked at one reasoning effort, whatever the caller asks. */
    private record AtEffort(ModelPort port, String effort) implements ModelPort {
        @Override
        public String model() {
            return port.model();
        }

        @Override
        public org.springframework.http.ResponseEntity<com.walpro.autobuilder.port.ChatResponse> ask(
                List<com.walpro.autobuilder.port.Message> conversation) {
            return port.ask(conversation, effort);
        }

        @Override
        public org.springframework.http.ResponseEntity<com.walpro.autobuilder.port.ChatResponse> ask(
                List<com.walpro.autobuilder.port.Message> conversation, String ignored) {
            return port.ask(conversation, effort);
        }

        @Override
        public java.time.Duration longestAsk() {
            return port.longestAsk();
        }
    }

    /** The first 16 hex digits of this class's bytes: a new build of the built-in is a new version of it. */
    CapabilityVersion version() {
        if (version == null) {
            var resource = "/" + BuiltInEvolution.class.getName().replace('.', '/') + ".class";
            try (var bytes = BuiltInEvolution.class.getResourceAsStream(resource)) {
                if (bytes == null) throw new IllegalStateException("Cannot read " + resource);
                version = new CapabilityVersion(com.walpro.autobuilder.util.HashingUtils.hashBytesSha256(bytes.readAllBytes())
                        .substring(0, 16));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return version;
    }

    private static CapabilityResult<Answer> success(Answer answer) {
        return new CapabilityResult.Success<>(answer, List.of(), Map.of());
    }

    /**
     * T6-T: why an answer that is otherwise well-formed is asked again, or null when it is not. Two reasons, both read
     * against the files as they are now:
     * <ul>
     *   <li>Every file it writes says exactly what the file says already -- it changes nothing. Ladder-rows run
     *       2026-10-14_18-10-40: twelve of 43 answers were the class as it stood, one of them ten times over 90 minutes;
     *       each cost a call, some a test run, and with the prompt nearly the same each time the answer did not move.
     *       Saying so changes the next request, which is what breaks the repetition.</li>
     *   <li>It rewrites a file {@link RewriteBrake} holds -- one rewritten before to no effect on the failing tests.</li>
     * </ul>
     * {@code counted}: the answer is being asked again for it (the brake counts that), not only checked.
     */
    String whatItChangesNot(String raw, Map<String, String> tree, boolean counted) {
        EvolutionOutcome parsed;
        try {
            parsed = parser.parse(raw, tree);
        } catch (RuntimeException e) {
            return null;
        }
        if (parsed == null || parsed.noOp()) return null;
        List<FileMutation> files = parsed.addedOrChangedFiles() == null ? List.of() : parsed.addedOrChangedFiles();
        boolean deletes = parsed.deletedFiles() != null && !parsed.deletedFiles().isEmpty();
        if (!files.isEmpty() && !deletes && files.stream().allMatch(f -> f != null && f.path() != null
                && tree.get(f.path()) != null && tree.get(f.path()).strip().equals(f.content() == null ? "" : f.content().strip()))) {
            return "it is identical to " + String.join(", ", files.stream().map(f -> f.path()).toList())
                    + " as the file stands now, so it changes nothing. Write the change the failing tests need -- an"
                    + " edit block of the part to change -- or answer #NoDiff if nothing needs to change";
        }
        if (rewriteBrake != null) {
            for (var f : files) {
                if (f == null || f.path() == null) continue;
                if (rewriteBrake.holds(f.path(), tree.get(f.path()), f.content())) {
                    if (counted) rewriteBrake.refused(f.path());
                    return "it rewrites " + f.path() + " again, and its last rewrite left the failing tests as they"
                            + " were. Change it with edit blocks -- each SEARCH part copied from the file as it stands --"
                            + " in the parts the failing tests run through";
                }
            }
        }
        return null;
    }

    private EvolutionOutcome preserveAdopted(EvolutionOutcome outcome) {
        if (protectedPaths == null || outcome == null) return outcome;
        List<FileMutation> files = outcome.addedOrChangedFiles() == null ? List.of()
                : outcome.addedOrChangedFiles().stream().map(f -> f == null || f.path() == null ? f
                        : new FileMutation(f.path(), protectedPaths.preserve("evolution", f.path(), f.content()))).toList();
        List<String> deleted = outcome.deletedFiles() == null ? List.of()
                : outcome.deletedFiles().stream().filter(d -> !protectedPaths.refuseDelete("evolution", d)).toList();
        return outcome.withAddedOrChangedFiles(files).withDeletedFiles(deleted);
    }

    /** The user prompt the sections make: each one after the first follows a blank line. */
    public static String prompt(List<CandidateCapability.Section> sections) {
        StringBuilder text = new StringBuilder();
        for (var section : sections) {
            if (!text.isEmpty()) text.append("\n\n");
            text.append(section.text());
        }
        return text.toString();
    }
}
