package com.walpro.autobuilder.core.merge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-EC: whether the project's own code uses a type an input brought, the one kind of intent line structure can answer.
 * A reading could not: field122 closed on "not read with a second reader" over an import with its own parser, field119
 * imported the reader, never called it and named its own parser after it (the rule and the trees:
 * {@code ~/.autobuilder/replay-intent}). So an import is not a use (field126), nor are comments, strings, or a type
 * nested in it (field130).
 *
 * <p>Referred to is what this answers, not reached, and not every call site an intent means.
 */
public final class IntentUse {

    /** Under an input's {@code meta/inputs/<id>}: the placed paths of the types its intent says to use. */
    public static final String USES_FILE = "/uses.txt";

    /** T1-GV: under an input's {@code meta/inputs/<id>}: each named type's text as it was brought, by placed path. */
    public static final String USES_COPY_DIR = "/uses/";

    private static final String MAIN_SOURCE = "src/main/java/";
    private static final Pattern NOT_CODE = Pattern.compile(
            "\"\"\"[\\s\\S]*?\"\"\"|//[^\\n]*|/\\*[\\s\\S]*?\\*/|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\s*import\\s+(static\\s+)?([\\w.*]+)\\s*;");

    /** A type nested in it is not it: field130 declared {@code CsvParser.Row} and kept its own parser to fill them. */
    private static final String NOT_NESTED = "(?!\\s*\\.\\s*[A-Z][a-z])";

    private IntentUse() {
    }

    public static boolean isMainType(String path) {
        return path.contains(MAIN_SOURCE) && path.endsWith(".java");
    }

    public static String simpleName(String path) {
        return path.substring(path.lastIndexOf('/') + 1).replace(".java", "");
    }

    /**
     * Those of {@code named} the project's own code does not use: directly, or through another of the input's types it
     * uses, as a project using {@code CatalogueEntry} uses the {@code Isbn} inside it. An input's own files prove nothing
     * by themselves: clitarget's {@code Main} calls its reader in every run.
     *
     * @param placed every path the input placed
     * @param tree   the project's files by path
     */
    public static List<String> unused(List<String> named, Set<String> placed, Map<String, String> tree) {
        return unused(named, placed, tree, Set.of());
    }

    /**
     * As {@link #unused(List, Set, Map)}, with the classes the project's build starts. T1-GV: a type is also used by
     * being run -- nothing refers to a start class in code (data/gradient-flower-field, 21:11: 'Use gradient as it is'
     * named {@code RainbowFrame}, the application's start class, and closure was refused). Only the start class itself
     * counts: what it calls is reached from the input's own code, which proves nothing (clitarget's {@code Main}).
     *
     * @param startClasses fully qualified names of the classes the project's build starts
     */
    public static List<String> unused(List<String> named, Set<String> placed, Map<String, String> tree,
                                      Set<String> startClasses) {
        Map<String, String> code = new LinkedHashMap<>();
        tree.forEach((path, text) -> {
            if (text != null && isMainType(path)) code.put(path, NOT_CODE.matcher(text).replaceAll("\"\""));
        });
        Map<String, String> brought = new LinkedHashMap<>();
        code.forEach((path, text) -> {
            if (placed.contains(path)) brought.put(path, qualified(path, text));
        });
        List<String> frontier = new ArrayList<>(code.keySet().stream().filter(p -> !placed.contains(p)).toList());
        Set<String> used = new HashSet<>();
        if (startClasses != null) brought.forEach((path, type) -> {
            if (startClasses.contains(type)) used.add(path);
        });
        while (!frontier.isEmpty()) {
            String text = code.get(frontier.remove(frontier.size() - 1));
            brought.forEach((path, type) -> {
                if (!used.contains(path) && refersTo(text, type)) {
                    used.add(path);
                    frontier.add(path);
                }
            });
        }
        return named.stream().filter(p -> !used.contains(p)).toList();
    }

    private static String qualified(String path, String code) {
        Matcher p = PACKAGE.matcher(code);
        return p.find() ? p.group(1) + "." + simpleName(path) : simpleName(path);
    }

    private static boolean refersTo(String code, String type) {
        String body = IMPORT.matcher(PACKAGE.matcher(code).replaceAll("")).replaceAll("");
        if (Pattern.compile("(?<![\\w.])" + Pattern.quote(type) + "\\b" + NOT_NESTED).matcher(body).find()) return true;
        int dot = type.lastIndexOf('.');
        String simple = type.substring(dot + 1);
        String pkg = dot < 0 ? "" : type.substring(0, dot);
        boolean named = Pattern.compile("(?<![\\w.])" + simple + "\\b" + NOT_NESTED).matcher(body).find();
        Matcher own = PACKAGE.matcher(code);
        if (named && (own.find() ? own.group(1) : "").equals(pkg)) return true;
        Matcher i = IMPORT.matcher(code);
        while (i.find()) {
            String imported = i.group(2);
            if (i.group(1) != null) {
                if (imported.startsWith(type + ".")) return true;   // what a static import brings has no type name at its uses
            } else if (named && (imported.equals(type) || imported.equals(pkg + ".*"))) {
                return true;
            }
        }
        return false;
    }
}
