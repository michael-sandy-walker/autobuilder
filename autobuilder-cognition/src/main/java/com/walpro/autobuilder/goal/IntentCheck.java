package com.walpro.autobuilder.goal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * T1-GV: what an input's intent says to use that the project does not use -- structure first, a model only where
 * structure has nothing to answer with.
 *
 * <ul>
 *   <li>A named type still in the project: {@link IntentUse} answers -- the project's own code refers to it, or the
 *       build starts it.</li>
 *   <li>A named type no longer in the project: no structure can refer to it, so the question is whether what it did is
 *       still done (data/gradient-flower-field: the merge moved the gradient drawing into {@code FlowerFieldCanvas} and
 *       deleted {@code RainbowFrame}). Asked with the type as it was and the project's code now; a {@code DONE} counts
 *       only when the file it names is one of the project's own sources. No original text, no answer, or an answer that
 *       cannot be read leaves the type missing -- the refusal is never lifted on a reading that did not happen.</li>
 * </ul>
 */
public final class IntentCheck {

    /**
     * T1-GV: whether the goal is the work item an intent-check refusal raised ({@code WorkItem.intentCheck}). Such an
     * item is completed only when the intent check passes -- gradient-flower-field-2 marked it completed on the
     * evaluation's word while closure kept refusing, and the item was reopened (closure 18:53 refused, 18:58
     * "completed", refused again, reopened).
     */
    public static boolean isWorkItem(com.walpro.autobuilder.run.goal.GoalView goal) {
        var item = goal == null ? null : goal.getPlanning().workItem();
        return item != null && item.intentCheck();
    }

    /**
     * A named type the project does not use: its path, the line saying what is missing (for the refusal), and the
     * line saying what would answer it (the work item's criterion).
     */
    public record Missing(String path, String missing, String criterion) {
    }

    /** Asks whether what a removed type did is still done ({@link InputComparison#stillDone}). */
    @FunctionalInterface
    public interface Asker {
        InputComparison.StillDoneVerdict ask(String type, String intent, String original, Map<String, String> code);
    }

    private IntentCheck() {
    }

    /**
     * @param intent       the intent, in the person's words (what to take from the input); may be null
     * @param named        the placed paths of the types the intent says to use
     * @param placed       every path the input placed
     * @param tree         the project's files by path
     * @param startClasses fully qualified names of the classes the project's build starts
     * @param originalOf   a removed type's text as it was, by path; null when it is not known
     * @param asker        the question for a removed type; null when no model is available
     * @param note         receives one line per question asked, for the log
     */
    public static List<Missing> missing(String intent, List<String> named, Set<String> placed, Map<String, String> tree,
                                        Set<String> startClasses, Function<String, String> originalOf, Asker asker,
                                        Consumer<String> note) {
        List<Missing> out = new ArrayList<>();
        for (String path : IntentUse.unused(named, placed, tree, startClasses)) {
            String type = IntentUse.simpleName(path);
            if (tree.containsKey(path)) {
                out.add(new Missing(path, type + " (" + path + ") is not used by the project's own code",
                        "The project's own code calls " + type + " (" + path + ")"));
                continue;
            }
            String original = originalOf == null ? null : originalOf.apply(path);
            if (original != null && asker != null) {
                InputComparison.StillDoneVerdict v = asker.ask(type, intent, original, mainCode(tree));
                String where = v.where() == null ? null : v.where().replace("`", "").strip();
                boolean counts = v.verdict() == InputComparison.StillDone.DONE && where != null
                        && IntentUse.isMainType(where) && tree.containsKey(where);
                if (note != null) {
                    note.accept(type + " is gone; asked whether what it did is still done: " + v.verdict()
                            + (where == null ? "" : " in " + where) + (counts ? " -- counted as used"
                            : v.verdict() == InputComparison.StillDone.DONE ? " -- not counted: no such source file" : "")
                            + (v.reason().isBlank() ? "" : " (" + v.reason() + ")"));
                }
                if (counts) continue;
            } else if (note != null) {
                note.accept(type + " is gone and " + (original == null ? "its text as it was is not known"
                        : "no model is available") + " -- it stays missing");
            }
            out.add(new Missing(path, type + " (" + path + ") is no longer in the project, and what it did was not"
                    + " found in the project's code", "The project's code still does what " + type + " (" + path + ") did"));
        }
        return out;
    }

    private static Map<String, String> mainCode(Map<String, String> tree) {
        Map<String, String> out = new LinkedHashMap<>();
        tree.forEach((path, text) -> {
            if (text != null && IntentUse.isMainType(path)) out.put(path, text);
        });
        return out;
    }
}
