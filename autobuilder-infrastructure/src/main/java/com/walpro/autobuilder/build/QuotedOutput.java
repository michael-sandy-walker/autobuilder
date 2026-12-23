package com.walpro.autobuilder.build;

import java.io.File;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * T1-II: a line of a build's or a program's output as it may be quoted in a goal. A goal is kept, exported and
 * compared, so the quote names nothing of the machine it was printed on, and the same failure of the same tree reads
 * the same every time: paths in the tree are relative to it, any other path under the user's home starts with
 * {@code ~}, and what changes from launch to launch is left out.
 */
final class QuotedOutput {

    /**
     * What changes between two launches of the same tree. Two observations of one failure seven minutes apart became
     * two goals because of these (run {@code 2026-07-30_04-36-29}, again in {@code 2026-12-22_23-56-02}).
     */
    private static final Pattern PER_LAUNCH = Pattern.compile(
            "\\[?\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(?::[\\d.,]+)?(?:[+-]\\d{2}:\\d{2}|Z)?\\]?" // timestamp
                    + "|(?<=\\b(?:INFO|WARN|ERROR|DEBUG|TRACE)\\s)\\d+"      // process id after the level
                    + "|(?:^|(?<=\\s))-\\s+\\d+(?=\\s+(?:INFO|WARN|ERROR|DEBUG|TRACE)\\b)" // process id before it
                    + "|\\s*\\bwith PID \\d+"
                    + "|\\s*\\([^()]*\\bstarted by \\S+ in [^()]*\\)"        // who launched it, and where
                    + "|\\[[a-z0-9]+-\\d+-exec-\\d+\\]"                      // request thread name
                    + "|(?<=localhost:)\\d+|(?<=port\\s)\\d+");               // ephemeral port

    private final String tree;
    private final String home;

    QuotedOutput(Path tree) {
        this(tree, System.getProperty("user.home"));
    }

    QuotedOutput(Path tree, String home) {
        this.tree = tree == null ? "" : tree.toAbsolutePath().normalize().toString();
        this.home = home == null ? "" : home;
    }

    /** The line without colour codes, per-launch values and the machine's own paths. */
    String of(String line) {
        String text = BuildErrorClassifier.ANSI_ESCAPE.matcher(line).replaceAll("");
        text = PER_LAUNCH.matcher(text).replaceAll("");
        return withoutMachinePaths(text).replaceAll("\\s{2,}", " ").strip();
    }

    /** The text with only its paths changed: for what a test said, where a time or a number is the value it saw. */
    String withoutMachinePaths(String text) {
        return shorten(shorten(text, tree, "", "."), home, "~" + File.separator, "~");
    }

    /** {@code dir} replaced where it is a whole directory: a path below it by {@code below}, itself by {@code itself}. */
    private static String shorten(String text, String dir, String below, String itself) {
        if (dir.length() < 2) return text;
        return text.replace(dir + File.separator, below)
                .replaceAll(Pattern.quote(dir) + "(?![\\w.-])", itself);
    }
}
