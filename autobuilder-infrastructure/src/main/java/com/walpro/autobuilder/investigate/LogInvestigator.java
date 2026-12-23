package com.walpro.autobuilder.investigate;

import com.walpro.autobuilder.capability.api.InvestigationCapability;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Answered;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Objection;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Place;
import com.walpro.autobuilder.capability.api.InvestigationCapability.Request;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ModelPort;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The host's side of an investigation: a question asked of the {@link InvestigationCapability} over the run's logs and,
 * when given, the project's files as they are now. Read-only. Every probe and its result are kept beside the answer, so a
 * reader can check the answer against what was actually seen.
 */
@Slf4j
@Component
public class LogInvestigator {

    public static final int DEFAULT_PROBES = 8;

    private final InvestigationCapability investigator;

    /** Records the investigations the host starts in a run; without one, as outside a run, nothing is recorded. */
    @Setter
    @Autowired(required = false)
    private CapabilityRunner runner = CapabilityRunner.unrecorded();

    public LogInvestigator(InvestigationCapability investigator) {
        if (!investigator.descriptor().contracts().contains(InvestigationCapability.CONTRACT)) {
            throw new IllegalArgumentException("Investigator " + investigator.descriptor().reference()
                    + " does not answer the investigation contract " + InvestigationCapability.CONTRACT);
        }
        this.investigator = investigator;
    }

    /** With the built-in investigator over {@code model} and nothing recorded, for tests. */
    public static LogInvestigator over(ModelPort model) {
        return new LogInvestigator(new BuiltInInvestigator(model));
    }

    /** One probe the model asked for and what it got back. */
    public record Step(String probe, String result) {
    }

    /**
     * The question, every step taken, and the answer; {@code answered} is false when no answer came back.
     *
     * @param source T4-MK: what the answer was read from -- the project's files by digest, and each log by name and
     *               length; null when nothing was read
     * @param places the lines the answer rests on, as it names them
     */
    public record Investigation(String question, List<Step> steps, String answer, boolean answered, String source,
                                List<Place> places) {
        public Investigation(String question, List<Step> steps, String answer, boolean answered) {
            this(question, steps, answer, answered, null, List.of());
        }
    }

    /**
     * Asked by another capability or outside a cycle, and recorded nowhere.
     *
     * @param logs each log's name and its lines, oldest first; a name is what the model uses in a probe
     * @param projectRoot the project as it is now, read-only; null when the question is about the logs alone
     */
    public Investigation investigate(String question, Map<String, List<String>> logs, Path projectRoot,
                                     int probes, String cycleId) {
        return investigate(question, logs, projectRoot, probes, cycleId, answer -> null, 0);
    }

    /** As above, started by the host for {@code scope}'s goal: an attempt of its own. */
    public Investigation investigateFor(CapabilityRunner.Scope scope, String question, Map<String, List<String>> logs,
                                        Path projectRoot, int probes) {
        return investigate(question, logs, projectRoot, probes, scope, runner, answer -> null, 0);
    }

    /**
     * T4-FA: as above, but an answer is not taken as it comes. {@code answerCheck} reads it against its sources and
     * returns an objection (what does not hold, and where the source says otherwise) or null to accept it. The question is
     * then asked again with the earlier answer and the objection, and every objection is kept as a step. After
     * {@code maxObjections} the next answer is returned as it is -- the caller checks it again.
     */
    public Investigation investigate(String question, Map<String, List<String>> logs, Path projectRoot,
                                     int probes, String cycleId, UnaryOperator<String> answerCheck, int maxObjections) {
        return investigate(question, logs, projectRoot, probes, new CapabilityRunner.Scope(cycleId, List.of()),
                CapabilityRunner.unrecorded(), answerCheck, maxObjections);
    }

    private Investigation investigate(String question, Map<String, List<String>> logs, Path projectRoot, int probes,
                                      CapabilityRunner.Scope scope, CapabilityRunner asked,
                                      UnaryOperator<String> answerCheck, int maxObjections) {
        var withheld = runner.withheld(investigator);
        if (withheld.isPresent()) {
            log.warn("T4-ME: nothing is investigated: {}", withheld.get());
            return new Investigation(question, List.of(), null, false);
        }
        String project = projectRoot == null || !Files.isDirectory(projectRoot) ? null : projectRoot.toString();
        Objection objection = null;
        for (int objections = 0; ; objections++) {
            var request = new Request(question, logs, project, probes, objection, scope.cycle());
            switch (asked.run(investigator, request, scope, answer -> answer instanceof Answered)) {
                case CapabilityResult.Failure<InvestigationCapability.Answer> failure -> {
                    log.info("T4-EE: the investigation was not made -- {}", failure.explanation());
                    return new Investigation(question, List.of(), null, false);
                }
                case CapabilityResult.Success<InvestigationCapability.Answer> success -> {
                    var steps = success.output().work().probes().stream().map(p -> new Step(p.asked(), p.result())).toList();
                    String read = success.output().work().read();
                    if (!(success.output() instanceof Answered answered)) {
                        return new Investigation(question, steps, null, false, read, List.of());
                    }
                    String text = objections < maxObjections ? answerCheck.apply(answered.text()) : null;
                    if (text == null) return new Investigation(question, steps, answered.text(), true, read, answered.places());
                    objection = new Objection(answered, text);
                }
            }
        }
    }
}
