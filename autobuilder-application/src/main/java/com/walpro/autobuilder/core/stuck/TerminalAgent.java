package com.walpro.autobuilder.core.stuck;

import com.walpro.autobuilder.capability.api.DiagnosisCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
/**
 * T4-DZ: the read-only terminal execution agent -- the OBSERVATION authority of the stuck layer.
 *
 * <p>Asked only when structure has said all it can about a signature and the failure came back. The
 * {@link DiagnosisCapability} proposes the fact that would let the move succeed and at most {@value #MAX_COMMANDS}
 * allow-listed commands that would show it; the commands run in a {@link ReadOnlyCopy} of the live
 * tree with the failed change and the compiler's block beside it; their output is the answer. The
 * model proposes, the commands answer -- the delivered answer is what was observed, never the model's
 * reading of it.
 *
 * <p>Every question and its commands, outputs and verdict are recorded in the graph for the run
 * ({@link TerminalAgentRecorder}) -- session data, kept where the other agents' records are, so later
 * sessions can put the same questions to another model.
 */
@Slf4j
@Component
public class TerminalAgent {

    static final int MAX_COMMANDS = 3;

    private final DiagnosisCapability diagnostician;
    private final CapabilityRunner runner;

    @Autowired(required = false)
    private TerminalAgentRecorder recorder;

    // Whether the read-only terminal agent may answer a stuck question by running commands in a copy of the tree.
    @Value("${autobuilder.stuck.terminal-agent.enabled:true}")
    private boolean enabled = true;

    public TerminalAgent(DiagnosisCapability diagnostician, CapabilityRunner runner) {
        if (!diagnostician.descriptor().contracts().contains(DiagnosisCapability.CONTRACT)) {
            throw new IllegalArgumentException("Diagnostician " + diagnostician.descriptor().reference()
                    + " does not answer the diagnosis contract " + DiagnosisCapability.CONTRACT);
        }
        this.diagnostician = diagnostician;
        this.runner = runner;
    }

    /** What the agent did for one question, as recorded. */
    public record Exchange(String signature, String proposedQuestion, List<ReadOnlyCopy.Result> commands,
                           boolean answered, boolean wroteToCopy, String modelReply) {
    }

    public boolean available() {
        return enabled;
    }

    /**
     * Asks which fact is missing and observes it. Never throws: an agent that cannot run is an
     * authority without an answer, and the ladder moves on to the operator.
     */
    public StuckDiagnosis.Asked ask(String signature, List<String> evidence, Map<String, String> liveTree,
                                    Map<String, String> candidate, CapabilityRunner.Scope scope) {
        String authority = "observation: commands run in a read-only copy of the tree, chosen by the model";
        String compiler = String.join("\n", evidence.stream().filter(e -> e.startsWith("compiler="))
                .map(e -> e.substring("compiler=".length())).toList());
        if (!available()) return new StuckDiagnosis.Asked("Which fact would let this move succeed?", authority, null, false);
        try (ReadOnlyCopy copy = ReadOnlyCopy.of(liveTree, candidate, compiler)) {
            String before = copy.contentHash();
            var answered = propose(signature, compiler, files(liveTree, candidate), scope);
            var proposed = answered instanceof DiagnosisCapability.Proposed p ? p
                    : new DiagnosisCapability.Proposed(null, List.of(), answered.transcript());
            String question = proposed.question();
            List<ReadOnlyCopy.Result> results = new ArrayList<>();
            for (List<String> argv : proposed.commands()) {
                if (results.size() >= MAX_COMMANDS) break;
                results.add(copy.run(argv));
            }
            boolean wrote = !before.equals(copy.contentHash());
            StringBuilder answer = new StringBuilder();
            boolean anyOutput = false;
            for (ReadOnlyCopy.Result r : results) {
                if (r.refused() != null) continue;
                String out = r.output() == null ? "" : r.output().strip();
                if (out.isEmpty() || out.startsWith("(could not run") || r.timedOut()) continue;
                anyOutput = true;
                answer.append("\n    $ ").append(String.join(" ", r.argv())).append('\n')
                        .append(indent(out));
            }
            Exchange exchange = new Exchange(signature, question, results, anyOutput, wrote, answered.transcript());
            if (recorder != null) recorder.record(scope.cycle(), exchange);
            if (wrote) log.error("T4-DZ: the read-only copy CHANGED while commands ran for '{}' -- answer withheld", signature);
            log.warn("T4-DZ: asked '{}' for '{}' -- {} command(s), {} refused, answered={}", question, signature, results.size(),
                    results.stream().filter(r -> r.refused() != null).count(), anyOutput && !wrote);
            if (!anyOutput || wrote) return new StuckDiagnosis.Asked(question == null ? "Which fact would let this move succeed?"
                    : question, authority, null, false);
            return new StuckDiagnosis.Asked(question, authority,
                    "Observed (commands run on the code as it stands; the question was the model's, the output is not):"
                            + (question == null ? "" : "\n    Question: " + question) + answer, false);
        } catch (Exception e) {
            log.warn("T4-DZ: the terminal agent could not answer '{}': {}", signature, e.getMessage());
            return new StuckDiagnosis.Asked("Which fact would let this move succeed?", authority, null, false);
        }
    }

    private DiagnosisCapability.Answer propose(String signature, String compiler, List<String> files,
                                               CapabilityRunner.Scope scope) {
        var request = new DiagnosisCapability.Request(signature, compiler, files, List.copyOf(ReadOnlyCopy.ALLOWED),
                MAX_COMMANDS, scope.cycle());
        return switch (runner.run(diagnostician, request, scope, answer -> answer instanceof DiagnosisCapability.Proposed)) {
            case CapabilityResult.Success<DiagnosisCapability.Answer> success -> success.output();
            case CapabilityResult.Failure<DiagnosisCapability.Answer> failure ->
                    throw new IllegalStateException(failure.explanation());
        };
    }

    private static List<String> files(Map<String, String> tree, Map<String, String> candidate) {
        List<String> out = new ArrayList<>(tree == null ? List.of() : tree.keySet());
        if (candidate != null) candidate.keySet().forEach(k -> out.add("candidate/" + k));
        out.add("COMPILER_OUTPUT.txt");
        return out;
    }

    private static String indent(String text) {
        return "      " + text.replace("\n", "\n      ");
    }
}
