package com.walpro.autobuilder.core.merge;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.dto.ChatResponse;
import com.walpro.autobuilder.client.dto.Message;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-EC slice 5: the questions a landing puts to a model, each checked offline against real answers before any code
 * read it (the rules and the answers: {@code ~/.autobuilder/replay5}). A question that gets no usable answer answers
 * nothing: nothing is raised, nothing is held, and the work goes on as before.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InputComparison {

    private static final String TYPES_SYSTEM = "You compare the types of two independently written software projects."
            + " Answer only in the format asked for.";
    private static final String DIFFERENCES_SYSTEM = "You compare a part of one software project with a part of another"
            + " that may denote the same thing. You name where they would behave differently. Answer only in the format asked for.";
    private static final String DECIDE_SYSTEM = "You decide how a merge of two software projects treats a difference"
            + " between them. Answer only in the format asked for.";
    private static final String CLAIM_SYSTEM = "You judge what happens to a requirement of one software project when that"
            + " project's code is brought into another project. Answer only in the format asked for.";

    private static final String OPTIONS_SYSTEM = "You help a person decide a conflict that arose when one software project"
            + " was brought into another. You lay out the ways it can be resolved and what each changes; the person decides."
            + " Answer only in the format asked for.";

    private static final String GOAL_SYSTEM = "You compare the goals of two software projects that are being merged into one."
            + " Answer only in the format asked for.";
    private static final String USE_SYSTEM = "You read what a person asks of a software project. Answer only in the format asked for.";
    private static final String TOGETHER_SYSTEM = "You check whether two decisions, made while one software project was"
            + " brought into another, can both hold in the merged project. Answer only in the format asked for.";

    /**
     * For a question whose answer is a complete list. At the run's "none" one named nothing for an intent saying "own
     * reader", and the other stopped at the first line of four stating a rule: the three left stood, closure refused the
     * decided 200 for them, and the loop put the 120 back (field128). At "low" both are exact.
     */
    private static final String LIST_EFFORT = "low";

    /** Whose requirements a {@link #contradicting} question is asked of. */
    public static final String BROUGHT = "BROUGHT";
    public static final String RECEIVING = "RECEIVING";

    private static final Pattern SAME = Pattern.compile("(?m)^\\s*SAME:\\s*(\\S+)");
    private static final Pattern DIFFERENCE = Pattern.compile("(?m)^\\s*DIFFERENCE:\\s*(.+?)\\s*\\|\\s*RECEIVING:\\s*(.+?)\\s*\\|\\s*OTHER:\\s*(.+?)\\s*$");

    private final LLMClient llmClient;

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

    private static final Pattern OPTION = Pattern.compile(
            "(?m)^\\s*OPTION:\\s*(.+?)\\s*\\|\\s*EFFECT:\\s*(.+?)\\s*(?:\\|\\s*BASE:\\s*(\\w+)\\W*?)?\\s*(\\|\\s*RECOMMENDED\\W*)?$",
            Pattern.CASE_INSENSITIVE);
    /** The recommendation as a number of its own: a mark at a line's end landed on the WHY line as often as not (field). */
    private static final Pattern RECOMMENDED = Pattern.compile("(?mi)^\\s*RECOMMENDED:\\s*(?:OPTION\\s*)?(\\d+)");
    private static final Pattern WHY = Pattern.compile("(?m)^\\s*WHY:\\s*(.+?)\\s*$");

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
        String form = aFile
                ? "OPTION: <the resolution> | EFFECT: <what it changes> | BASE: <RECEIVING, BROUGHT or NONE>"
                + "\n\nBASE says whose file the merged file starts from, keeping what that file declares: RECEIVING for the"
                + " receiving project's, BROUGHT for the brought project's, NONE when it is written anew from both."
                : "OPTION: <the resolution> | EFFECT: <what it changes>";
        String answer = ask(OPTIONS_SYSTEM, "THE RECEIVING PROJECT IS FOR:\n" + specification
                + "\n\nANOTHER PROJECT WAS BROUGHT INTO IT, FOR THIS:\n" + intent
                + "\n\nTHE CONFLICT (" + kind + "): " + subject + "\nTHE RECEIVING PROJECT: " + receiving
                + "\nTHE BROUGHT PROJECT: " + other
                + "\n\nList two to four ways to resolve it: keeping the receiving project's side, taking the brought"
                + " project's, and any combination of the two that makes sense here. Write each resolution as the rule or"
                + " instruction the merged project should follow, in one sentence, then what choosing it changes for the"
                + " merged project. One line each, in this form:\n\n" + form
                + "\n\nThen say which one option you recommend for this project and the reason it was brought in -- by its number,"
                + " counting from 1 -- and why, on two lines:\n\nRECOMMENDED: <number>\nWHY: <one sentence>");
        List<Option> found = new ArrayList<>();
        int inline = -1;
        Matcher m = OPTION.matcher(answer);
        while (m.find() && found.size() < 4) {
            if (m.group(4) != null && inline < 0) inline = found.size();
            found.add(new Option(m.group(1), m.group(2), false, null, aFile ? baseOf(m.group(3)) : null));
        }
        if (found.isEmpty()) return List.of();
        Matcher why = WHY.matcher(answer);
        String reason = why.find() ? why.group(1).replaceFirst("\\s*\\|\\s*RECOMMENDED\\W*$", "") : null;
        Matcher number = RECOMMENDED.matcher(answer);
        int pick = number.find() ? Integer.parseInt(number.group(1)) - 1 : inline;
        if (pick < 0 || pick >= found.size()) {
            // Options without a usable recommendation: one short question about the list it already wrote.
            String again = ask(OPTIONS_SYSTEM, "These are the options for resolving a conflict:\n\n" + answer
                    + "\n\nWhich one do you recommend? Answer with its number, counting from 1, and why, on two lines:"
                    + "\n\nRECOMMENDED: <number>\nWHY: <one sentence>");
            Matcher n2 = RECOMMENDED.matcher(again);
            pick = n2.find() ? Integer.parseInt(n2.group(1)) - 1 : -1;
            Matcher w2 = WHY.matcher(again);
            if (w2.find()) reason = w2.group(1);
        }
        List<Option> out = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            boolean recommended = i == pick;
            out.add(new Option(found.get(i).resolution(), found.get(i).effect(), recommended, recommended ? reason : null,
                    found.get(i).base()));
        }
        return out;
    }

    /** The BASE field as a decision records it: receiving, input (the brought side), or null. */
    static String baseOf(String field) {
        if (field == null) return null;
        return switch (field.strip().toUpperCase(java.util.Locale.ROOT)) {
            case "RECEIVING" -> com.walpro.autobuilder.goal.purpose.InputEvent.FOR_RECEIVING;
            case "BROUGHT" -> com.walpro.autobuilder.goal.purpose.InputEvent.FOR_INPUT;
            default -> null;
        };
    }

    /** The receiving types that deal with the same concept or rule as {@code source}. */
    public List<String> sameConcept(String specification, List<String> receivingTypes, String source) {
        String answer = ask(TYPES_SYSTEM, "THE RECEIVING PROJECT'S SPECIFICATION:\n" + specification
                + "\n\nTHE RECEIVING PROJECT'S TYPES:\n" + String.join("\n", receivingTypes)
                + "\n\nA TYPE OF ANOTHER PROJECT:\n" + source
                + "\n\nWhich receiving types deal with the same concept or the same rule as this type? Name each on one"
                + " line, or write NONE. Do not explain.\n\nSAME: <receiving type>");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = SAME.matcher(answer);
        while (m.find()) {
            String name = m.group(1).substring(m.group(1).lastIndexOf('/') + 1);
            if (!name.equalsIgnoreCase("NONE")) out.add(name);
        }
        return List.copyOf(out);
    }

    /** Where the two would give a different result for the same input. Each side must carry what it refers to. */
    public List<Difference> differences(String specification, String receiving, String other) {
        String answer = ask(DIFFERENCES_SYSTEM, "THE RECEIVING PROJECT'S SPECIFICATION:\n" + specification
                + "\n\nTHE RECEIVING PROJECT'S CODE:\n" + receiving + "\n\nTHE OTHER PROJECT'S CODE:\n" + other
                + "\n\nList every rule or limit on which the two would give a different result for the same input: one"
                + " line each, in this form. Only list a rule the receiving project actually has. If it has no rule on"
                + " this, that is not a difference. Do not list differences of style, naming or structure. If there are"
                + " none, write NONE.\n\nDIFFERENCE: <what> | RECEIVING: <its rule> | OTHER: <its rule>");
        List<Difference> out = new ArrayList<>();
        Matcher m = DIFFERENCE.matcher(answer);
        while (m.find()) out.add(new Difference(m.group(1), m.group(2), m.group(3)));
        return out;
    }

    /**
     * T4-EG: whether two goals, one from each project, are the same piece of work -- asked only for a pair structure
     * could not settle (the text differs and the criteria do not largely agree).
     */
    public boolean sameGoal(String specification, String ours, String theirs) {
        String answer = ask(GOAL_SYSTEM, "BOTH PROJECTS ARE FOR:\n" + specification
                + "\n\nA GOAL OF THE RECEIVING PROJECT:\n" + ours
                + "\n\nA GOAL OF THE PROJECT BROUGHT INTO IT:\n" + theirs
                + "\n\nAre these the same piece of work -- would finishing one finish the other? SAME only when they ask"
                + " for the same thing; a goal that is a part of the other, or covers more, is DIFFERENT.\n\nANSWER: SAME or DIFFERENT");
        return answer.contains("SAME") && !answer.contains("DIFFERENT");
    }

    /** True when the operator's intent names this rule, deciding it for the input. */
    public boolean settledByIntent(String intent, Difference d) {
        String answer = ask(DECIDE_SYSTEM, "WHAT THE OPERATOR SAID THE OTHER PROJECT IS BROUGHT IN FOR:\n" + intent
                + "\n\nA DIFFERENCE BETWEEN THE TWO PROJECTS:\n" + d.what() + ". RECEIVING: " + d.receiving() + ". OTHER: "
                + d.other() + ".\n\nDoes what the operator said decide this difference in the other project's favour?"
                + " SETTLED only when it names this rule; OPEN otherwise.\n\nANSWER: SETTLED or OPEN");
        return answer.contains("SETTLED") && !answer.contains("OPEN");
    }

    /** True when a claim the input carried cannot be true of the merged project. */
    public boolean contradicts(String specification, String intent, String claim) {
        String answer = ask(CLAIM_SYSTEM, "THE RECEIVING PROJECT IS FOR:\n" + specification
                + "\n\nANOTHER PROJECT'S CODE WAS BROUGHT INTO IT, FOR THIS:\n" + intent
                + "\n\nA REQUIREMENT THE BROUGHT PROJECT HAD SATISFIED ON ITS OWN:\n" + claim
                + "\n\nCan this requirement still be true of the merged project? Answer APPLIES when it is about code or"
                + " behaviour the merged project can have alongside the receiving project's purpose, even if that code"
                + " needs work. Answer CONTRADICTS only when it cannot be true of the merged project, because it"
                + " conflicts with what the receiving project is.\n\nVERDICT: APPLIES or CONTRADICTS\nREASON: one sentence");
        return answer.contains("VERDICT: CONTRADICTS");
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

    private static final Pattern VERDICT = Pattern.compile("(?m)^\\s*VERDICT:\\s*(CONTRADICTS|TENSION|TOGETHER)\\b");
    private static final Pattern REASON = Pattern.compile("(?m)^\\s*REASON:\\s*(.+?)\\s*$");

    private static final String STILL_DONE_SYSTEM = "You check whether a software project still does what one of its"
            + " types did, after a change removed that type. Answer only in the format asked for.";
    private static final Pattern DONE_VERDICT = Pattern.compile("(?m)^\\s*VERDICT:\\s*(DONE|GONE)\\b");
    private static final Pattern WHERE = Pattern.compile("(?m)^\\s*WHERE:\\s*(\\S+)\\s*$");
    /** Characters of the project's code shown with the question; a code base beyond it is shown in part, and says so. */
    static final int STILL_DONE_CODE_CHARS = 60_000;

    /**
     * T1-GV: what a removed type did, still done or not. {@code DONE}: the behaviour is in the project's code and
     * reached; {@code where} names the file. {@code GONE}: it is not. {@code UNKNOWN}: the question could not be asked
     * or its answer not read -- never read as done.
     */
    public enum StillDone { DONE, GONE, UNKNOWN }

    /** The verdict, the file the model names for a {@code DONE} (null otherwise), and its one-sentence reason. */
    public record StillDoneVerdict(StillDone verdict, String where, String reason) {
    }

    /**
     * T1-GV: an intent ({@code intent}, the person's words) said to use {@code type}; the type is no longer in the project (data/gradient-flower-field:
     * the merge moved the gradient drawing into {@code FlowerFieldCanvas} and deleted {@code RainbowFrame}). Structure
     * cannot answer for a type that is gone, so this asks whether what it did is still done, with the type as it was
     * and the project's code now as the evidence. The caller checks that the named file exists.
     */
    public StillDoneVerdict stillDone(String type, String intent, String original, Map<String, String> code) {
        StringBuilder shown = new StringBuilder();
        int omitted = 0;
        for (Map.Entry<String, String> e : code.entrySet()) {
            String block = "--- " + e.getKey() + " ---\n" + e.getValue() + "\n";
            if (shown.length() + block.length() > STILL_DONE_CODE_CHARS) { omitted++; continue; }
            shown.append(block);
        }
        String answer = ask(STILL_DONE_SYSTEM, "A project was brought into this one with this intent -- what the person"
                + " asked to take from it:\n" + (intent == null || intent.isBlank() ? "(not recorded)" : intent)
                + "\n\nThe intent was read as asking the project to use the type " + type + ". The type is no longer in"
                + " the project.\n\n" + type + " AS IT WAS:\n" + original + "\n\nTHE PROJECT'S CODE NOW:\n" + shown
                + (omitted == 0 ? "" : "(" + omitted + " more file(s) not shown for space.)\n")
                + "\nDoes the project still do what the intent asks of " + type + " -- the behaviour a user of the"
                + " project sees, wherever its code now lives -- and is that code reached when the project runs?"
                + " Judge the behaviour, not how the code is written: the same behaviour written differently is done."
                + " DONE when it is; name the one file that does it. GONE when the behaviour is missing, or present but"
                + " never reached."
                + "\n\nVERDICT: DONE or GONE\nWHERE: <the file's path as shown above, or NONE>\nREASON: one sentence");
        Matcher v = DONE_VERDICT.matcher(answer);
        if (!v.find()) return new StillDoneVerdict(StillDone.UNKNOWN, null, "");
        Matcher w = WHERE.matcher(answer);
        String where = w.find() && !w.group(1).equalsIgnoreCase("NONE") ? w.group(1) : null;
        Matcher r = REASON.matcher(answer);
        StillDone verdict = StillDone.valueOf(v.group(1));
        return new StillDoneVerdict(verdict, verdict == StillDone.DONE ? where : null, r.find() ? r.group(1) : "");
    }

    /**
     * T4-EY: two decisions, each described with what lies under it (what each project had, how it was decided, what
     * now holds), asked whether both can hold in the merged project.
     */
    public PairVerdict together(String specification, String first, String second) {
        String answer = ask(TOGETHER_SYSTEM, "THE MERGED PROJECT IS FOR:\n" + specification
                + "\n\nDECISION 1:\n" + first + "\n\nDECISION 2:\n" + second
                + "\n\nCan the merged project satisfy both decisions at the same time?"
                + " CONTRADICTS when following one makes the other impossible, or one needs what the other removes."
                + " TENSION when both can hold, but only in a particular way their words do not say -- name that way."
                + " TOGETHER when they do not affect each other, or plainly fit together."
                + "\n\nVERDICT: CONTRADICTS, TENSION or TOGETHER\nREASON: one sentence");
        Matcher v = VERDICT.matcher(answer);
        if (!v.find()) return new PairVerdict(Together.UNKNOWN, "");
        Matcher r = REASON.matcher(answer);
        return new PairVerdict(Together.valueOf(v.group(1)), r.find() ? r.group(1) : "");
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
        StringBuilder numbered = new StringBuilder();
        for (int i = 0; i < decisions.size(); i++) numbered.append(i + 1).append(". ").append(decisions.get(i)).append("\n\n");
        String answer = ask(TOGETHER_SYSTEM, LIST_EFFORT, "THE MERGED PROJECT IS FOR:\n" + specification
                + "\n\nTHE DECISIONS:\n" + numbered
                + "Which pairs of these decisions might not hold together in the merged project -- one makes the other"
                + " impossible, needs what the other removes, or both can hold only in a particular way their words do"
                + " not say? Name every such pair; a pair you are unsure of is named too. Pairs about unrelated things are"
                + " not named.\n\nPAIRS: <pairs as i-j separated by commas, or NONE>");
        if (answer.isBlank()) return null;
        int at = answer.lastIndexOf("PAIRS:");
        if (at < 0) return null;
        List<int[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("(\\d+)\\s*-\\s*(\\d+)").matcher(answer.substring(at));
        while (m.find()) {
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            int i = Math.min(a, b), j = Math.max(a, b);
            if (i >= 1 && j <= decisions.size() && i != j && out.stream().noneMatch(p -> p[0] == i && p[1] == j)) {
                out.add(new int[]{i, j});
            }
        }
        return out;
    }

    /** The requirements, of {@code lines}, that state the receiving rule of {@code d}. */
    public List<String> stating(List<String> lines, Difference d) {
        StringBuilder numbered = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) numbered.append(i + 1).append(". ").append(lines.get(i)).append('\n');
        String answer = ask(DECIDE_SYSTEM, LIST_EFFORT, "THE RECEIVING PROJECT'S REQUIREMENTS:\n" + numbered + "\nA DIFFERENCE: "
                + d.what() + ". RECEIVING: " + d.receiving() + ". OTHER: " + d.other()
                + ".\n\nWhich requirements state the receiving rule of this difference? Give their numbers, or NONE."
                + "\n\nLINES: <numbers separated by commas>");
        return numbered(answer, lines);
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
        StringBuilder numbered = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) numbered.append(i + 1).append(". ").append(lines.get(i)).append('\n');
        String answer = ask(DECIDE_SYSTEM, LIST_EFFORT, "THE " + side + " PROJECT'S REQUIREMENTS:\n" + numbered
                + "\nTHE DECISION ON \"" + subject + "\": " + decided
                + "\n\nWhich requirements cannot hold together with this decision, because they ask for behaviour the decision"
                + " removes or replaces? A requirement the decision still allows is not named, and neither is one about"
                + " something else. Give their numbers, or NONE."
                + "\n\nLINES: <numbers separated by commas>");
        return numbered(answer, lines);
    }

    private static List<String> numbered(String answer, List<String> lines) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(answer.substring(Math.max(0, answer.lastIndexOf("LINES:"))));
        while (m.find()) {
            int n = Integer.parseInt(m.group());
            if (n >= 1 && n <= lines.size() && !out.contains(lines.get(n - 1))) out.add(lines.get(n - 1));
        }
        return out;
    }

    /**
     * The types, of {@code types}, the intent requires to be used rather than written again; only names on the list
     * count. Replayed on the intent, not its obligations: the generated lines lose "use", and never name a type.
     */
    public List<String> typesToUse(String label, String intent, List<String> types) {
        String answer = ask(USE_SYSTEM, LIST_EFFORT, "A project is being brought into another one, with this intent:\n\n" + intent
                + "\n\nTHE TYPES THE BROUGHT PROJECT, " + label + ", CONTAINS:\n" + String.join("\n", types)
                + "\n\nWhich of these types does the intent require the receiving project's code to call or use, rather"
                + " than writing the same thing itself? Name a type only if the intent asks for what it does to come from"
                + " the brought project. A type whose work the intent does not ask to reuse is not named."
                + "\n\nTYPES: <names separated by commas, or NONE>");
        Set<String> said = new LinkedHashSet<>(List.of(answer.substring(answer.lastIndexOf("TYPES:") + 1).split("\\W+")));
        return types.stream().filter(said::contains).toList();
    }

    private String ask(String system, String user) {
        return ask(system, null, user);
    }

    private String ask(String system, String effort, String user) {
        try (var purpose = com.walpro.autobuilder.client.LlmCallContext.scopeIfUnscoped("project-input")) {
            ResponseEntity<ChatResponse> r = llmClient.ask(List.of(new Message("system", system), new Message("user", user)), effort);
            return r == null || r.getBody() == null || r.getBody().getFirstContent() == null ? "" : r.getBody().getFirstContent();
        } catch (Exception e) {
            log.warn("T4-EC: a comparison call failed ({}) -- it answers nothing", e.getMessage());
            return "";
        }
    }
}
