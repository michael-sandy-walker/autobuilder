package com.walpro.autobuilder.investigate;

import com.walpro.autobuilder.capability.api.InvestigationCapability;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * T4-EU: reads the lines of the project a check's statement is about. A check that keeps refusing states
 * what it found ("X is called only in T, which asserts nothing"); the fact that settles whether the work or
 * the check is wrong is the lines themselves, beside that statement.
 *
 * <p>A model finds the places, by probing the project's files ({@link LogInvestigator}); what is handed on is
 * only the LINES at the places it cites, read here from the files as they are now. Its own reading of them is
 * kept apart, labelled, for the operator -- it never reaches a prompt (the user's decision 2026-10-04: the
 * stuck layer does not act on a model's reading of a stuck case). A place the files do not have is left out,
 * so a citation cannot put a line into a prompt that no file holds.
 */
@Slf4j
@Component
public class EvidenceReader {

    static final int MAX_PLACES = 4;
    static final int MAX_LINES_PER_PLACE = 30;
    static final int PROBES = 8;

    private final LogInvestigator investigator;
    private final boolean enabled;

    public EvidenceReader(LogInvestigator investigator,
                          // Whether a refusal that comes back after its first answer has the lines it is about read from the project's files and set beside it (T4-EU).
                          @Value("${autobuilder.stuck.evidence-read.enabled:true}") boolean enabled) {
        this.investigator = investigator;
        this.enabled = enabled;
    }

    /** Some lines of one file, as they are now. */
    public record Place(String path, int first, int last, List<String> lines) {
        public String render() {
            StringBuilder sb = new StringBuilder(path).append(':').append(first).append('-').append(last).append('\n');
            for (int i = 0; i < lines.size(); i++) sb.append("  ").append(first + i).append(": ").append(lines.get(i)).append('\n');
            return sb.toString();
        }
    }

    /**
     * @param places       the lines the statement is about, read from the files; empty when none was found
     * @param modelReading the investigating model's own answer, whole -- a model's reading, for the operator only
     * @param probes       the probes it took, in order
     */
    public record Reading(List<Place> places, String modelReading, List<String> probes) {
        public boolean found() {
            return !places.isEmpty();
        }
    }

    static String question(String statement) {
        return "A check of this project keeps refusing with this statement:\n" + statement + "\n\n"
                + "Find the places in the project's files that this statement is about -- the code it names, as it is now. "
                + "Answer with one line per place, at most " + MAX_PLACES + ", each in the form\n"
                + "<path>:<first line>-<last line>\n"
                + "with at most " + MAX_LINES_PER_PLACE + " lines per place, the narrowest range that shows it. "
                + "After the places, one sentence: do those lines show what the statement says, or something else?";
    }

    /** The lines {@code statement} is about in {@code project}; nothing found when it is off, or no place holds. An attempt
     * for {@code scope}'s goal: the host starts it. */
    public Reading read(String statement, Path project, CapabilityRunner.Scope scope) {
        if (!enabled || statement == null || statement.isBlank() || project == null || !Files.isDirectory(project)) {
            return new Reading(List.of(), null, List.of());
        }
        LogInvestigator.Investigation inv;
        try {
            inv = investigator.investigateFor(scope, question(statement), Map.of(), project, PROBES);
        } catch (RuntimeException e) {
            log.info("T4-EU: the evidence could not be looked for -- {}", e.getMessage());
            return new Reading(List.of(), null, List.of());
        }
        List<String> probes = inv.steps().stream().map(LogInvestigator.Step::probe).toList();
        if (!inv.answered()) return new Reading(List.of(), null, probes);
        return new Reading(linesAt(inv.places(), new ProjectTree(project)), inv.answer(), probes);
    }

    /** The lines of the places an answer rests on that the tree holds, each once, in the answer's order. */
    static List<Place> linesAt(List<InvestigationCapability.Place> places, ProjectTree tree) {
        List<Place> out = new ArrayList<>();
        for (var place : places) {
            if (out.size() >= MAX_PLACES) break;
            List<String> lines = tree.lines(place.source());
            if (lines == null || lines.isEmpty()) continue;
            int first = Math.max(1, place.first());
            int last = Math.min(lines.size(), Math.min(place.last(), first + MAX_LINES_PER_PLACE - 1));
            if (first > last) continue;
            var read = new Place(place.source(), first, last, List.copyOf(lines.subList(first - 1, last)));
            if (!out.contains(read)) out.add(read);
        }
        return out;
    }
}
