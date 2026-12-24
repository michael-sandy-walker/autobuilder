package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.InputComparisonCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autobuilder's own comparison of an input with the project: one prompt a question, each checked offline against real
 * answers before any code read it (T4-EC; {@code ~/.autobuilder/replay5}).
 */
@Component
@RequiredArgsConstructor
public class BuiltInInputComparison implements InputComparisonCapability {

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

    private static final String USE_SYSTEM = "You read what a person asks of a software project. Answer only in the format asked for.";
    private static final String TOGETHER_SYSTEM = "You check whether two decisions, made while one software project was"
            + " brought into another, can both hold in the merged project. Answer only in the format asked for.";

    /**
     * For a question whose answer is a complete list. At the run's "none" one named nothing for an intent saying "own
     * reader", and the other stopped at the first line of four stating a rule: the three left stood, closure refused the
     * decided 200 for them, and the loop put the 120 back (field128). At "low" both are exact.
     */
    private static final String LIST_EFFORT = "low";

    private static final Pattern SAME = Pattern.compile("(?m)^\\s*SAME:\\s*(\\S+)");
    private static final Pattern DIFFERENCE = Pattern.compile("(?m)^\\s*DIFFERENCE:\\s*(.+?)\\s*\\|\\s*RECEIVING:\\s*(.+?)\\s*\\|\\s*OTHER:\\s*(.+?)\\s*$");
    private static final Pattern OPTION = Pattern.compile(
            "(?m)^\\s*OPTION:\\s*(.+?)\\s*\\|\\s*EFFECT:\\s*(.+?)\\s*(?:\\|\\s*BASE:\\s*(\\w+)\\W*?)?\\s*(\\|\\s*RECOMMENDED\\W*)?$",
            Pattern.CASE_INSENSITIVE);
    /** The recommendation as a number of its own: a mark at a line's end landed on the WHY line as often as not (field). */
    private static final Pattern RECOMMENDED = Pattern.compile("(?mi)^\\s*RECOMMENDED:\\s*(?:OPTION\\s*)?(\\d+)");
    private static final Pattern WHY = Pattern.compile("(?m)^\\s*WHY:\\s*(.+?)\\s*$");
    private static final Pattern VERDICT = Pattern.compile("(?m)^\\s*VERDICT:\\s*(CONTRADICTS|TENSION|TOGETHER)\\b");
    private static final Pattern REASON = Pattern.compile("(?m)^\\s*REASON:\\s*(.+?)\\s*$");

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "input-comparison"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInInputComparison.class))), "Autobuilder's comparison of an input with the project",
                Set.of(new CapabilityType("autobuilder", "input-comparison", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk().multipliedBy(2);
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        try {
            return new CapabilityResult.Success<>(switch (request) {
                case SameConcept q -> sameConcept(q);
                case Differing q -> differences(q);
                case TypesToUse q -> typesToUse(q);
                case SettledByIntent q -> settledByIntent(q);
                case Impossible q -> impossible(q);
                case Stating q -> stating(q);
                case RuledOut q -> ruledOut(q);
                case PairsToAsk q -> pairs(q);
                case BothHold q -> together(q);
                case Resolving q -> options(q);
            }, List.of(), Map.of());
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
    }

    private Answer sameConcept(SameConcept q) {
        String answer = ask(TYPES_SYSTEM, null, "THE RECEIVING PROJECT'S SPECIFICATION:\n" + q.specification()
                + "\n\nTHE RECEIVING PROJECT'S TYPES:\n" + String.join("\n", q.types())
                + "\n\nA TYPE OF ANOTHER PROJECT:\n" + q.source()
                + "\n\nWhich receiving types deal with the same concept or the same rule as this type? Name each on one"
                + " line, or write NONE. Do not explain.\n\nSAME: <receiving type>");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = SAME.matcher(answer);
        while (m.find()) {
            String name = m.group(1).substring(m.group(1).lastIndexOf('/') + 1);
            if (!name.equalsIgnoreCase("NONE")) out.add(name);
        }
        return new Names(List.copyOf(out));
    }

    private Answer differences(Differing q) {
        String answer = ask(DIFFERENCES_SYSTEM, null, "THE RECEIVING PROJECT'S SPECIFICATION:\n" + q.specification()
                + "\n\nTHE RECEIVING PROJECT'S CODE:\n" + q.receiving() + "\n\nTHE OTHER PROJECT'S CODE:\n" + q.brought()
                + "\n\nList every rule or limit on which the two would give a different result for the same input: one"
                + " line each, in this form. Only list a rule the receiving project actually has. If it has no rule on"
                + " this, that is not a difference. Do not list differences of style, naming or structure. If there are"
                + " none, write NONE.\n\nDIFFERENCE: <what> | RECEIVING: <its rule> | OTHER: <its rule>");
        List<Difference> out = new ArrayList<>();
        Matcher m = DIFFERENCE.matcher(answer);
        while (m.find()) out.add(new Difference(m.group(1), m.group(2), m.group(3)));
        return new Differences(out);
    }

    private Answer typesToUse(TypesToUse q) {
        String answer = ask(USE_SYSTEM, LIST_EFFORT, "A project is being brought into another one, with this intent:\n\n" + q.intent()
                + "\n\nTHE TYPES THE BROUGHT PROJECT, " + q.project() + ", CONTAINS:\n" + String.join("\n", q.types())
                + "\n\nWhich of these types does the intent require the receiving project's code to call or use, rather"
                + " than writing the same thing itself? Name a type only if the intent asks for what it does to come from"
                + " the brought project. A type whose work the intent does not ask to reuse is not named."
                + "\n\nTYPES: <names separated by commas, or NONE>");
        Set<String> said = new LinkedHashSet<>(List.of(answer.substring(answer.lastIndexOf("TYPES:") + 1).split("\\W+")));
        return new Names(q.types().stream().filter(said::contains).toList());
    }

    private Answer settledByIntent(SettledByIntent q) {
        Difference d = q.difference();
        String answer = ask(DECIDE_SYSTEM, null, "WHAT THE OPERATOR SAID THE OTHER PROJECT IS BROUGHT IN FOR:\n" + q.intent()
                + "\n\nA DIFFERENCE BETWEEN THE TWO PROJECTS:\n" + d.what() + ". RECEIVING: " + d.receiving() + ". OTHER: "
                + d.brought() + ".\n\nDoes what the operator said decide this difference in the other project's favour?"
                + " SETTLED only when it names this rule; OPEN otherwise.\n\nANSWER: SETTLED or OPEN");
        return new Decided(answer.contains("SETTLED") && !answer.contains("OPEN"));
    }

    private Answer impossible(Impossible q) {
        String answer = ask(CLAIM_SYSTEM, null, "THE RECEIVING PROJECT IS FOR:\n" + q.specification()
                + "\n\nANOTHER PROJECT'S CODE WAS BROUGHT INTO IT, FOR THIS:\n" + q.intent()
                + "\n\nA REQUIREMENT THE BROUGHT PROJECT HAD SATISFIED ON ITS OWN:\n" + q.requirement()
                + "\n\nCan this requirement still be true of the merged project? Answer APPLIES when it is about code or"
                + " behaviour the merged project can have alongside the receiving project's purpose, even if that code"
                + " needs work. Answer CONTRADICTS only when it cannot be true of the merged project, because it"
                + " conflicts with what the receiving project is.\n\nVERDICT: APPLIES or CONTRADICTS\nREASON: one sentence");
        return new Decided(answer.contains("VERDICT: CONTRADICTS"));
    }

    private Answer stating(Stating q) {
        Difference d = q.difference();
        String answer = ask(DECIDE_SYSTEM, LIST_EFFORT, "THE RECEIVING PROJECT'S REQUIREMENTS:\n" + numbered(q.requirements(), "\n") + "\nA DIFFERENCE: "
                + d.what() + ". RECEIVING: " + d.receiving() + ". OTHER: " + d.brought()
                + ".\n\nWhich requirements state the receiving rule of this difference? Give their numbers, or NONE."
                + "\n\nLINES: <numbers separated by commas>");
        return lines(answer);
    }

    private Answer ruledOut(RuledOut q) {
        String answer = ask(DECIDE_SYSTEM, LIST_EFFORT, "THE " + q.side() + " PROJECT'S REQUIREMENTS:\n" + numbered(q.requirements(), "\n")
                + "\nTHE DECISION ON \"" + q.subject() + "\": " + q.decided()
                + "\n\nWhich requirements cannot hold together with this decision, because they ask for behaviour the decision"
                + " removes or replaces? A requirement the decision still allows is not named, and neither is one about"
                + " something else. Give their numbers, or NONE."
                + "\n\nLINES: <numbers separated by commas>");
        return lines(answer);
    }

    private Answer pairs(PairsToAsk q) {
        String answer = ask(TOGETHER_SYSTEM, LIST_EFFORT, "THE MERGED PROJECT IS FOR:\n" + q.specification()
                + "\n\nTHE DECISIONS:\n" + numbered(q.decisions(), "\n\n")
                + "Which pairs of these decisions might not hold together in the merged project -- one makes the other"
                + " impossible, needs what the other removes, or both can hold only in a particular way their words do"
                + " not say? Name every such pair; a pair you are unsure of is named too. Pairs about unrelated things are"
                + " not named.\n\nPAIRS: <pairs as i-j separated by commas, or NONE>");
        int at = answer.lastIndexOf("PAIRS:");
        if (at < 0) return new Unusable("the reply names no pairs", answer);
        List<Pair> out = new ArrayList<>();
        Matcher m = Pattern.compile("(\\d+)\\s*-\\s*(\\d+)").matcher(answer.substring(at));
        while (m.find()) out.add(new Pair(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
        return new Pairs(out);
    }

    private Answer together(BothHold q) {
        String answer = ask(TOGETHER_SYSTEM, null, "THE MERGED PROJECT IS FOR:\n" + q.specification()
                + "\n\nDECISION 1:\n" + q.first() + "\n\nDECISION 2:\n" + q.second()
                + "\n\nCan the merged project satisfy both decisions at the same time?"
                + " CONTRADICTS when following one makes the other impossible, or one needs what the other removes."
                + " TENSION when both can hold, but only in a particular way their words do not say -- name that way."
                + " TOGETHER when they do not affect each other, or plainly fit together."
                + "\n\nVERDICT: CONTRADICTS, TENSION or TOGETHER\nREASON: one sentence");
        Matcher v = VERDICT.matcher(answer);
        if (!v.find()) return new Unusable("the reply holds no verdict", answer);
        Matcher r = REASON.matcher(answer);
        return new Together(Holding.valueOf(v.group(1)), r.find() ? r.group(1) : "");
    }

    private Answer options(Resolving q) {
        String form = q.aFile()
                ? "OPTION: <the resolution> | EFFECT: <what it changes> | BASE: <RECEIVING, BROUGHT or NONE>"
                + "\n\nBASE says whose file the merged file starts from, keeping what that file declares: RECEIVING for the"
                + " receiving project's, BROUGHT for the brought project's, NONE when it is written anew from both."
                : "OPTION: <the resolution> | EFFECT: <what it changes>";
        String answer = ask(OPTIONS_SYSTEM, null, "THE RECEIVING PROJECT IS FOR:\n" + q.specification()
                + "\n\nANOTHER PROJECT WAS BROUGHT INTO IT, FOR THIS:\n" + q.intent()
                + "\n\nTHE CONFLICT (" + q.kind() + "): " + q.subject() + "\nTHE RECEIVING PROJECT: " + q.receiving()
                + "\nTHE BROUGHT PROJECT: " + q.brought()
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
            found.add(new Option(m.group(1), m.group(2), false, null, q.aFile() ? baseOf(m.group(3)) : null));
        }
        if (found.isEmpty()) return new Unusable("the reply lists no option", answer);
        Matcher why = WHY.matcher(answer);
        String reason = why.find() ? why.group(1).replaceFirst("\\s*\\|\\s*RECOMMENDED\\W*$", "") : null;
        Matcher number = RECOMMENDED.matcher(answer);
        int pick = number.find() ? Integer.parseInt(number.group(1)) - 1 : inline;
        if (pick < 0 || pick >= found.size()) {
            // Options without a usable recommendation: one short question about the list it already wrote.
            String again = recommendation(answer);
            Matcher n2 = RECOMMENDED.matcher(again);
            pick = n2.find() ? Integer.parseInt(n2.group(1)) - 1 : -1;
            Matcher w2 = WHY.matcher(again);
            if (w2.find()) reason = w2.group(1);
        }
        List<Option> out = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            Option o = found.get(i);
            out.add(new Option(o.resolution(), o.effect(), i == pick, i == pick ? reason : null, o.base()));
        }
        return new Options(out);
    }

    /** Empty when it cannot be asked: the options stand without a recommendation. */
    private String recommendation(String options) {
        try {
            return ask(OPTIONS_SYSTEM, null, "These are the options for resolving a conflict:\n\n" + options
                    + "\n\nWhich one do you recommend? Answer with its number, counting from 1, and why, on two lines:"
                    + "\n\nRECOMMENDED: <number>\nWHY: <one sentence>");
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static Side baseOf(String field) {
        if (field == null) return null;
        return switch (field.strip().toUpperCase(Locale.ROOT)) {
            case "RECEIVING" -> Side.RECEIVING;
            case "BROUGHT" -> Side.BROUGHT;
            default -> null;
        };
    }

    private static String numbered(List<String> texts, String end) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) out.append(i + 1).append(". ").append(texts.get(i)).append(end);
        return out.toString();
    }

    /** The numbers after the last {@code LINES:}, or all when the reply is bare. */
    private static Answer lines(String answer) {
        List<Integer> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\d+").matcher(answer.substring(Math.max(0, answer.lastIndexOf("LINES:"))));
        while (m.find()) out.add(Integer.parseInt(m.group()));
        return new Lines(out);
    }

    /** The model's words, empty when it gives none; a call that fails throws. */
    private String ask(String system, String effort, String user) {
        try (var purpose = LlmCallContext.scopeIfUnscoped("project-input")) {
            var r = llmClient.ask(List.of(new Message("system", system), new Message("user", user)), effort);
            return r == null || r.getBody() == null || r.getBody().getFirstContent() == null ? "" : r.getBody().getFirstContent();
        }
    }
}
