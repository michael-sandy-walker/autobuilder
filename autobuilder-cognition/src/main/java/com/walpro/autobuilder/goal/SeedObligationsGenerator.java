package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.SpecificationReadingCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import com.walpro.autobuilder.run.goal.SeedRequirements;
import com.walpro.autobuilder.run.goal.SeedObligationsFile;
/**
 * T4-CQ: writes {@link SeedObligationsFile} for a root goal that has none, with each line already
 * carrying its {@code rule:} or {@code gate: tests} marker.
 *
 * <p><b>Why generated.</b> Both adopted projects' files were marked by hand, and each marking was a
 * fix for a false completion or a false incompletion: a rule a model would not confirm halted a
 * finished run, and "the whole test suite passes" was put to a model reading source while the test
 * gate had just run it green. An operator adopting a third project would have to know all of that.
 * A {@link SpecificationReadingCapability} splits the seed and says of each line how it is answered; this writes the
 * file. One that is withdrawn or fails leaves no file, and the derived split stands.
 *
 * <p><b>Still the operator's to correct.</b> The written file is a proposal: it reads back
 * {@code PRISTINE}, and a hand edit reads back {@code EDITED} and is never overwritten. This only
 * writes when there is nothing usable to overwrite -- absent, malformed, or a model-written file
 * whose seed has since moved -- the same table {@link SeedObligationsFile} already decides by.
 *
 * <p><b>The unsafe direction is guarded.</b> A line wrongly marked {@code rule:} leaves closure one
 * question short, which is the false-completion direction; a line wrongly left unmarked adds one.
 * So the prompt says "when unsure, check", an unknown prefix is kept as an ordinary obligation, and
 * a split with no checkable line at all is refused rather than written -- closure would then have
 * nothing to ask.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.obligations.generate", havingValue = "true")
public class SeedObligationsGenerator {

    /** What the marker itself means, for a gate line the model wrote without its claim. */
    static final String TEST_GATE_CLAIM = "The project's own test suite passes.";

    /** What the log and the journal name a reading by: it belongs to no cycle. */
    private static final String WORK = "seed-obligations";

    private final SpecificationReadingCapability reader;
    private final CapabilityRunner runner;
    private final FileService fileService;
    private GoalTree goals;

    public SeedObligationsGenerator(SpecificationReadingCapability reader, CapabilityRunner runner, FileService fileService) {
        if (!reader.descriptor().contracts().contains(SpecificationReadingCapability.CONTRACT)) {
            throw new IllegalArgumentException("Specification reader " + reader.descriptor().reference()
                    + " does not answer the specification reading contract " + SpecificationReadingCapability.CONTRACT);
        }
        this.reader = reader;
        this.runner = runner;
        this.fileService = fileService;
    }

    /** The goal a reading serves; optional (a reading is recorded under no goal without it). */
    @Autowired(required = false)
    void useGoals(GoalTree goals) {
        this.goals = goals;
    }

    /**
     * Write the obligations file for {@code seedText} when the target has nothing usable. Never
     * throws: without a file the derived split runs exactly as before.
     */
    public void ensureFor(String seedText) {
        ensureFor(seedText, SeedObligationsFile.PATH);
    }

    /** T4-EC: the same for one input's text, its file at {@code path}. */
    public void ensureFor(String seedText, String path) {
        if (seedText == null || seedText.isBlank()) return;
        try {
            String existing = fileService.exists(path) ? fileService.readFile(path) : null;
            var state = SeedObligationsFile.read(existing, seedText).state();
            if (state != SeedObligationsFile.State.ABSENT && state != SeedObligationsFile.State.MALFORMED
                    && state != SeedObligationsFile.State.SEED_MOVED) {
                log.info("T4-CQ: {} is {} -- kept, not regenerated", path, state);
                return;
            }
            List<String> lines = ask(seedText, List.of());
            // The objective is the one sentence the operator wrote as "finished"; a split without it
            // leaves closure never asking it. Asked once more, naming what was left out; still
            // missing, the seed's own words are added as a check -- the direction that can only add
            // a question at closure, never remove one.
            List<String> missing = ObjectiveCoverage.missing(seedText, lines);
            if (!missing.isEmpty()) {
                log.warn("T4-CQ: the generated split leaves out {} OBJECTIVE clause(s) {} -- asking again",
                        missing.size(), missing);
                List<String> retried = ask(seedText, missing);
                List<String> stillMissing = ObjectiveCoverage.missing(seedText, retried);
                if (stillMissing.size() < missing.size()) {
                    lines = retried;
                    missing = stillMissing;
                }
            }
            if (lines.stream().noneMatch(SeedObligationsGenerator::isCheckable)) {
                log.warn("T4-CQ: the generated split has no checkable line ({} lines) -- not written; "
                        + "the derived split stands", lines.size());
                return;
            }
            if (!missing.isEmpty()) {
                log.warn("T4-CQ: the split still leaves out {} -- added in the seed's own words", missing);
                lines = new ArrayList<>(lines);
                lines.addAll(missing);
            }
            fileService.ensureFolderExists("bootstrap");
            fileService.writeFile(path, SeedObligationsFile.render(seedText, lines));
            long rules = lines.stream().filter(SeedRequirements::isRule).count();
            long gates = lines.stream().filter(l -> SeedRequirements.gateOf(l) != null).count();
            log.warn("T4-CQ: wrote {} ({} was {}): {} obligations, {} marked rule:, {} marked gate: tests "
                    + "-- review it; a hand edit is kept", path, path,
                    state, lines.size(), rules, gates);
        } catch (Exception e) {
            log.warn("T4-CQ: could not generate {}: {} -- the derived split stands",
                    path, e.getMessage());
        }
    }

    /**
     * Lines a reverse-engineered seed carries as CONTEXT -- what the project is, how it is used, what a section adds
     * up to, what its source declares (T4-EQ, written by {@code SeedRefiner}). They inform whoever builds and are
     * never checked, so they are not given to the split: on 2026-11-16 a {@code Declared:} line came back as the
     * obligation {@code Labeler.ALPHABET is "ABCDEFGHJKLMNPRTVWX"}, which would hold later work to a private
     * constant's name.
     */
    public static final List<String> CONTEXT_PREFIXES = List.of("What it is:", "How it is used:", "In short:", "Declared:");

    /** The seed without its context lines, for the split only; the file stays keyed to the whole seed. */
    static String withoutContext(String seedText) {
        StringBuilder sb = new StringBuilder();
        for (String raw : seedText.split("\\R", -1)) {
            String l = raw.strip();
            if (CONTEXT_PREFIXES.stream().anyMatch(p -> l.regionMatches(true, 0, p, 0, p.length()))) continue;
            sb.append(raw).append('\n');
        }
        return sb.toString();
    }

    /** The obligations as file lines; none when the reading gives no usable answer. */
    private List<String> ask(String seedText, List<String> leftOut) {
        var root = goals == null ? null : goals.rootGoalEntity();
        var scope = new CapabilityRunner.Scope(WORK, root == null ? List.of() : List.of(root.getId()));
        var request = new SpecificationReadingCapability.Request(withoutContext(seedText), leftOut, WORK);
        return switch (runner.run(reader, request, scope, answer -> answer instanceof SpecificationReadingCapability.Read)) {
            case CapabilityResult.Failure<SpecificationReadingCapability.Answer> failure ->
                    throw new IllegalStateException(failure.explanation());
            case CapabilityResult.Success<SpecificationReadingCapability.Answer> success ->
                    success.output() instanceof SpecificationReadingCapability.Read read
                            ? read.obligations().stream().map(SeedObligationsGenerator::line).toList() : List.of();
        };
    }

    /** An obligation as the file has it: a check without a marker, the others with theirs. */
    private static String line(SpecificationReadingCapability.Obligation o) {
        return switch (o.kind()) {
            case CHECK -> o.text();
            case RULE -> SeedRequirements.RULE_MARKER + " " + o.text();
            case TESTS_PASS -> SeedRequirements.GATE_MARKER + " " + SeedRequirements.GATE_TESTS + " "
                    + (o.text().isEmpty() ? TEST_GATE_CLAIM : o.text());
        };
    }

    private static boolean isCheckable(String line) {
        return !SeedRequirements.isRule(line) && SeedRequirements.gateOf(line) == null;
    }
}
