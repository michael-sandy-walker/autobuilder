package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.InputComparisonCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * T4-EC slice 5: the questions a landing asks about an input beside the project. A question that gets no usable answer answers
 * nothing: nothing is raised, nothing is held, and the work goes on as before.
 */
@Slf4j
@Service
public class InputComparison {

    private static final CapabilityRunner.Scope SCOPE = new CapabilityRunner.Scope("project-input", List.of());

    /** Whose requirements a {@link #contradicting} question is asked of. */
    public static final String BROUGHT = "BROUGHT";
    public static final String RECEIVING = "RECEIVING";

    private final InputComparisonCapability comparison;
    private final CapabilityRunner runner;

    public InputComparison(InputComparisonCapability comparison, CapabilityRunner runner) {
        if (!comparison.descriptor().contracts().contains(InputComparisonCapability.CONTRACT)) {
            throw new IllegalArgumentException("Input comparison " + comparison.descriptor().reference()
                    + " does not answer the input comparison contract " + InputComparisonCapability.CONTRACT);
        }
        this.comparison = comparison;
        this.runner = runner;
    }

    public record Difference(String what, String receiving, String other) {
    }

    /**
     * T4-ED: one way a conflict can be resolved, as it would be written down, and what it changes; at most one of a
     * conflict's options is {@code recommended}, with {@code why} in one sentence.
     */
    public record Option(String resolution, String effect, boolean recommended, String why, String base) {
        public Option(String resolution, String effect) {
            this(resolution, effect, false, null, null);
        }

        public Option(String resolution, String effect, boolean recommended, String why) {
            this(resolution, effect, recommended, why, null);
        }
    }

    /**
     * T4-ED: the ways a held conflict can be resolved -- either side as it is, and what a combination would be -- each
     * with what it changes, for the operator to choose from or rewrite. Advice only: nothing is decided here.
     *
     * @param kind what the conflict is about: a rule both projects have, a file both have, or a requirement the
     *             brought project carried that may not hold here
     */
    public List<Option> options(String specification, String intent, String kind, String subject, String receiving,
                                String other) {
        return options(specification, intent, kind, subject, receiving, other, false);
    }

    /**
     * T1-GX: as above; for a file both projects have ({@code aFile}), each option also says whose file the merged file
     * starts from -- the receiving project's, the brought one's, or neither -- as a field of its own ({@link Option#base},
     * {@code receiving} / {@code input} / null), so the decision records it and nothing reads it out of the wording.
     */
    public List<Option> options(String specification, String intent, String kind, String subject, String receiving,
                                String other, boolean aFile) {
        return ask(new InputComparisonCapability.Resolving(specification, intent, kind, subject, receiving, other, aFile),
                InputComparisonCapability.Options.class).map(InputComparisonCapability.Options::options).orElse(List.of()).stream()
                .map(o -> new Option(o.resolution(), o.effect(), o.recommended(), o.why(), baseOf(o.base()))).toList();
    }

    /** Whose file the merged one starts from, as a decision records it: receiving, input (the brought side), or null. */
    private static String baseOf(InputComparisonCapability.Side side) {
        if (side == null) return null;
        return switch (side) {
            case RECEIVING -> com.walpro.autobuilder.run.goal.InputEvent.FOR_RECEIVING;
            case BROUGHT -> com.walpro.autobuilder.run.goal.InputEvent.FOR_INPUT;
        };
    }

    /** The receiving types that deal with the same concept or rule as {@code source}. */
    public List<String> sameConcept(String specification, List<String> receivingTypes, String source) {
        return ask(new InputComparisonCapability.SameConcept(specification, receivingTypes, source),
                InputComparisonCapability.Names.class).map(InputComparisonCapability.Names::names).orElse(List.of());
    }

    /** Where the two would give a different result for the same input. Each side must carry what it refers to. */
    public List<Difference> differences(String specification, String receiving, String other) {
        return ask(new InputComparisonCapability.Differing(specification, receiving, other),
                InputComparisonCapability.Differences.class).map(InputComparisonCapability.Differences::differences)
                .orElse(List.of()).stream().map(d -> new Difference(d.what(), d.receiving(), d.brought())).toList();
    }

    /** True when the operator's intent names this rule, deciding it for the input. */
    public boolean settledByIntent(String intent, Difference d) {
        return ask(new InputComparisonCapability.SettledByIntent(intent, asked(d)), InputComparisonCapability.Decided.class)
                .map(InputComparisonCapability.Decided::yes).orElse(false);
    }

    /** True when a claim the input carried cannot be true of the merged project. */
    public boolean contradicts(String specification, String intent, String claim) {
        return ask(new InputComparisonCapability.Impossible(specification, intent, claim), InputComparisonCapability.Decided.class)
                .map(InputComparisonCapability.Decided::yes).orElse(false);
    }

    /**
     * T4-EY: whether two decisions can both hold. {@code CONTRADICTS}: following one makes the other impossible.
     * {@code TENSION}: both can hold, but only in a particular way the words do not say (the reason names it --
     * "remove the menu bar" and "pause via menu items" hold together with a popup menu; the operator says which).
     * {@code TOGETHER}: no conflict. {@code UNKNOWN}: the question could not be asked or its answer not read -- never
     * read as no contradiction.
     */
    public enum Together { CONTRADICTS, TENSION, TOGETHER, UNKNOWN }

    /** A pair's verdict and the model's one-sentence reason (empty when {@link Together#UNKNOWN}). */
    public record PairVerdict(Together verdict, String reason) {
    }

    /**
     * T4-EY: two decisions, each described with what lies under it (what each project had, how it was decided, what
     * now holds), asked whether both can hold in the merged project.
     */
    public PairVerdict together(String specification, String first, String second) {
        return ask(new InputComparisonCapability.BothHold(specification, first, second), InputComparisonCapability.Together.class)
                .map(t -> new PairVerdict(Together.valueOf(t.holding().name()), t.reason()))
                .orElse(new PairVerdict(Together.UNKNOWN, ""));
    }

    /**
     * T4-EY: one screening question over many decisions at once -- the pairs worth asking {@link #together} about. One
     * call for any number of decisions, instead of one a pair (seven decisions are 21 pairs; a click cannot wait for
     * 21 calls). Each named pair is then asked in full. {@code decisions} are numbered from 1; a pair is
     * {@code int[]{i, j}} with 1-based numbers, i < j. Empty when no pair is named; null when the call failed or its
     * answer could not be read, so the caller can tell "nothing to ask" from "could not narrow".
     */
    public List<int[]> screen(String specification, List<String> decisions) {
        if (decisions.size() < 2) return List.of();
        var answer = ask(new InputComparisonCapability.PairsToAsk(specification, decisions), InputComparisonCapability.Pairs.class);
        if (answer.isEmpty()) return null;
        List<int[]> out = new ArrayList<>();
        for (InputComparisonCapability.Pair pair : answer.get().pairs()) {
            int i = Math.min(pair.first(), pair.second()), j = Math.max(pair.first(), pair.second());
            if (i >= 1 && j <= decisions.size() && i != j && out.stream().noneMatch(p -> p[0] == i && p[1] == j)) {
                out.add(new int[]{i, j});
            }
        }
        return out;
    }

    /** The requirements, of {@code lines}, that state the receiving rule of {@code d}. */
    public List<String> stating(List<String> lines, Difference d) {
        return named(new InputComparisonCapability.Stating(lines, asked(d)), lines);
    }

    /**
     * T1-GQ: the brought project's lines that cannot hold beside a decided rule. A decision for the receiving project,
     * or the operator's own, rejects some of what the brought project said; its lines for that keep counting otherwise
     * ({@code data/gradient}, 2026-11-13: "remove the menu bar entirely" decided, and "The menu includes an option to
     * specify a username." refused closure until the run paused). Asked of the decided rule, not of the other side as
     * a whole, because an own resolution may keep part of it (the greeting kept, the menu dropped).
     *
     * <p>T1-GR: asked of the receiving project's lines as well ({@link #RECEIVING}), for an own resolution -- which
     * keeps the receiving rule as often as it replaces it ("random flowers overlaid on a radial rainbow gradient"
     * keeps the gradient; {@link #stating} retired the four gradient lines all the same).
     *
     * @param side {@link #BROUGHT} or {@link #RECEIVING}: whose requirements {@code lines} are
     */
    public List<String> contradicting(String side, List<String> lines, String subject, String decided) {
        if (lines.isEmpty()) return List.of();
        return named(new InputComparisonCapability.RuledOut(InputComparisonCapability.Side.valueOf(side), lines, subject, decided), lines);
    }

    /** The lines an answer names by number; a number that is no line is ignored. */
    private List<String> named(InputComparisonCapability.Request question, List<String> lines) {
        List<String> out = new ArrayList<>();
        for (int n : ask(question, InputComparisonCapability.Lines.class).map(InputComparisonCapability.Lines::numbers).orElse(List.of())) {
            if (n >= 1 && n <= lines.size() && !out.contains(lines.get(n - 1))) out.add(lines.get(n - 1));
        }
        return out;
    }

    /**
     * The types, of {@code types}, the intent requires to be used rather than written again; only names on the list
     * count. Replayed on the intent, not its obligations: the generated lines lose "use", and never name a type.
     */
    public List<String> typesToUse(String label, String intent, List<String> types) {
        List<String> named = ask(new InputComparisonCapability.TypesToUse(label, intent, types), InputComparisonCapability.Names.class)
                .map(InputComparisonCapability.Names::names).orElse(List.of());
        return types.stream().filter(named::contains).toList();
    }

    private static InputComparisonCapability.Difference asked(Difference d) {
        return new InputComparisonCapability.Difference(d.what(), d.receiving(), d.other());
    }

    /**
     * The answer {@code question} asks for; empty when it could not be asked or gave no usable one. Recorded as no attempt:
     * an input has its own record, and the operator's review.
     */
    private <A extends InputComparisonCapability.Answer> Optional<A> ask(InputComparisonCapability.Request question, Class<A> wanted) {
        String why = runner.withheld(comparison).orElse(null);
        if (why == null) {
            switch (CapabilityRunner.unrecorded().run(comparison, question, SCOPE, wanted::isInstance)) {
                case CapabilityResult.Failure<InputComparisonCapability.Answer> failure -> why = failure.explanation();
                case CapabilityResult.Success<InputComparisonCapability.Answer> success -> {
                    if (wanted.isInstance(success.output())) return Optional.of(wanted.cast(success.output()));
                    why = success.output() instanceof InputComparisonCapability.Unusable no ? no.reason()
                            : "it answered another question";
                }
            }
        }
        log.warn("T4-EC: {} -- no answer ({}); it settles nothing", question.getClass().getSimpleName(), why);
        return Optional.empty();
    }
}
