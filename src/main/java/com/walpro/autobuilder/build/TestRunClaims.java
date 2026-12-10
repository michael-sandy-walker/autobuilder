package com.walpro.autobuilder.build;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.walpro.autobuilder.run.build.TestRunReport;
import com.walpro.autobuilder.structure.AdoptionManifest;
/**
 * Whether a criterion's WHOLE claim is that tests pass -- and whether a test run proves it.
 *
 * <p>stuck-questions run 2026-09-26_14-44: the completion verifier's prompt carried "PROJECT TEST RUN
 * ... 29 run, 0 failed -- the suite PASSES" with the rule that it is an observation, and the local model
 * still answered "StuckQuestionsSpecTest passes in full" with a cross. The root was refused, the refusal
 * became a work item, and the loop then "fixed" working code until the suite failed. A claim about a
 * test run has an authority -- the run -- and it should not rest on a reader that contradicted it.
 *
 * <p><b>Narrow on purpose, because this can only CONFIRM.</b> Only a criterion whose entire claim is a
 * passing test class or suite matches (a trailing parenthetical and "with no regressions" are allowed);
 * anything compound -- "passes and covers every route" -- is left to the reader. A named class must be
 * in the report with every case passed; the suite claim needs the whole run green. {@link #answer} also
 * says when the run CONTRADICTS such a claim (the user's decision 2026-10-02: the record answers first).
 */
public final class TestRunClaims {

    private static final Pattern SUITE = Pattern.compile(
            "(?:the )?(?:whole |full |entire )?(?:project'?s? )?(?:own )?(?:test )?suite(?: under \\S+)? passes"
                    + "(?: in full)?(?: with no regressions)?|all tests pass(?: under \\S+)?");

    private static final Pattern CLASS = Pattern.compile(
            "(?:(?i:every test in |all tests in |the tests in ))?([A-Z][A-Za-z0-9_]*Tests?) pass(?:es)?(?: in full)?");

    /**
     * A parenthetical that only lists test classes, anywhere in the claim: "The full test suite (ATest,
     * BTest) passes" (receiver-questions run 2026-09-26_21-50-02 -- the loop's own wording, which neither
     * pattern matched, so the reader's wrong cross on a green run stood and the goal never closed). Each
     * class it names must have run green too, so the claim stays one this can only confirm.
     */
    private static final Pattern LISTED_CLASSES = Pattern.compile(
            "\\s*\\(((?:[A-Z][A-Za-z0-9_]*Tests?)(?:\\s*,\\s*(?:and\\s+)?[A-Z][A-Za-z0-9_]*Tests?)*)\\)");

    /**
     * The shape of a claim that tests keep passing, in the words planners write for a subgoal that only
     * guards what exists: "The existing tests in src/test/java continue to pass without modification"
     * (receiver-questions run 2026-09-28_21-17-47). Used to RECOGNISE such a claim ({@link #isClaim}),
     * never to prove one: the "without modification" half is a separate claim this class cannot confirm.
     */
    private static final Pattern CONTINUES = Pattern.compile(
            "(?:all |every |the )?(?:the )?(?:existing |current |project'?s? )?(?:own )?(?:unit )?tests?(?: (?:in|under) \\S+)?"
                    + " (?:continue to |still |keep |all )?pass(?:es|ing)?(?: without (?:modification|changes?|being (?:modified|changed)))?");

    private TestRunClaims() {
    }

    /** A guard's words: the tests are the ones that already exist, and they are to KEEP passing. */
    private static final Pattern GUARD = Pattern.compile("\\b(?:existing|current|continue|still|keep|without)\\b");

    /**
     * Whether {@code criterion} is, as a whole, a GUARD over the tests that exist -- "the existing tests
     * continue to pass without modification" -- a claim a test run answers and no change can satisfy by
     * itself. A bare "every test in QuillSpecTest passes" is NOT one: while those tests fail it is the work
     * itself (receiver-questions' own "every test in ReceiverQuestionsSpecTest passes"). Shape only.
     */
    public static boolean isGuardClaim(String criterion) {
        if (criterion == null || criterion.isBlank()) return false;
        String lower = normalise(criterion).toLowerCase(Locale.ROOT);
        return CONTINUES.matcher(lower).matches() && GUARD.matcher(lower).find();
    }

    /**
     * T4-EC: the record's answer to a GUARD claim ({@link #isGuardClaim}) -- "All existing tests in src/test/java pass
     * without modification". Both halves have an authority: the run of this tree says whether the tests pass, the
     * changes since adoption whether an existing test file was modified (a test file added since is not an existing
     * one). TRUE when both hold, FALSE when either is contradicted, null when not such a claim, or when the claim
     * says "without modification" and no changes since adoption are known.
     */
    public static Boolean answerGuard(String criterion, TestRunReport report, AdoptionManifest.Changes changes) {
        if (report == null || !isGuardClaim(criterion)) return null;
        if (!report.passes()) return Boolean.FALSE;
        if (!normalise(criterion).toLowerCase(Locale.ROOT).contains("without")) return Boolean.TRUE;
        if (changes == null) return null;
        boolean touched = changes.modified().stream().anyMatch(TestRunClaims::isTestSource)
                || changes.removed().stream().anyMatch(TestRunClaims::isTestSource);
        return !touched;
    }

    private static boolean isTestSource(String path) {
        return path.replace('\\', '/').startsWith("src/test/");
    }

    private static String normalise(String criterion) {
        return LISTED_CLASSES.matcher(criterion.strip().replaceAll("`", "")).replaceAll("")
                .replaceAll("\\s*\\([^()]*\\)\\s*$", "")
                .replaceAll("[.\\s]+$", "");
    }

    /** True when {@code criterion} claims only that tests pass, and {@code report} shows exactly that. */
    public static boolean provenBy(String criterion, TestRunReport report) {
        if (criterion == null || report == null || !report.passes()) return false;
        String claim = criterion.strip().replaceAll("`", "");
        Matcher listed = LISTED_CLASSES.matcher(claim);
        List<String> named = new java.util.ArrayList<>();
        while (listed.find()) {
            for (String n : listed.group(1).split("\\s*,\\s*(?:and\\s+)?")) named.add(n.strip());
        }
        claim = LISTED_CLASSES.matcher(claim).replaceAll("")
                .replaceAll("\\s*\\([^()]*\\)\\s*$", "")   // "(all test methods green)"
                .replaceAll("[.\\s]+$", "");
        for (String n : named) {
            if (!ranGreen(n, report)) return false;
        }
        if (SUITE.matcher(claim.toLowerCase(Locale.ROOT)).matches()) return true;
        Matcher m = CLASS.matcher(claim);
        if (!m.matches()) return false;
        return ranGreen(m.group(1), report);
    }

    /**
     * T6-T: whether {@code criterion} is, as a whole, a claim that tests pass -- the suite, or named test classes --
     * which only a test run can answer.
     */
    public static boolean isClaim(String criterion) {
        if (criterion == null) return false;
        String claim = LISTED_CLASSES.matcher(criterion.strip().replaceAll("`", "")).replaceAll("")
                .replaceAll("\\s*\\([^()]*\\)\\s*$", "")
                .replaceAll("[.\\s]+$", "");
        return SUITE.matcher(claim.toLowerCase(Locale.ROOT)).matches() || CLASS.matcher(claim).matches();
    }

    /**
     * The test run's answer to {@code criterion}: TRUE when it claims only that tests pass and the run shows
     * it, FALSE when the run shows one of those tests failing (or, for the suite, any), null when it is not
     * such a claim or names a class the run did not contain (a reading answers it).
     */
    public static Boolean answer(String criterion, TestRunReport report) {
        if (criterion == null || report == null) return null;
        String claim = criterion.strip().replaceAll("`", "");
        Matcher listed = LISTED_CLASSES.matcher(claim);
        List<String> named = new java.util.ArrayList<>();
        while (listed.find()) {
            for (String n : listed.group(1).split("\\s*,\\s*(?:and\\s+)?")) named.add(n.strip());
        }
        claim = LISTED_CLASSES.matcher(claim).replaceAll("")
                .replaceAll("\\s*\\([^()]*\\)\\s*$", "")
                .replaceAll("[.\\s]+$", "");
        Matcher m = CLASS.matcher(claim);
        boolean suite = SUITE.matcher(claim.toLowerCase(Locale.ROOT)).matches();
        if (!suite && !m.matches()) return null;
        if (!suite) named.add(m.group(1));
        if (suite && !report.passes()) return false;
        Boolean all = Boolean.TRUE;
        for (String n : named) {
            Boolean green = green(n, report);
            if (Boolean.FALSE.equals(green)) return false;
            if (green == null) all = null;
        }
        return all;
    }

    /** TRUE when the class ran with every case passed, FALSE when it ran with one not passed, null when it did not run. */
    private static Boolean green(String simple, TestRunReport report) {
        for (Map.Entry<String, List<TestRunReport.Case>> e : report.byClass().entrySet()) {
            String cls = e.getKey();
            if (!cls.equals(simple) && !cls.endsWith("." + simple)) continue;
            if (e.getValue().isEmpty()) return null;
            return e.getValue().stream().allMatch(c -> c.outcome() == TestRunReport.Outcome.PASSED);
        }
        return null;
    }

    private static boolean ranGreen(String simple, TestRunReport report) {
        for (Map.Entry<String, List<TestRunReport.Case>> e : report.byClass().entrySet()) {
            String cls = e.getKey();
            if (!cls.equals(simple) && !cls.endsWith("." + simple)) continue;
            return !e.getValue().isEmpty()
                    && e.getValue().stream().allMatch(c -> c.outcome() == TestRunReport.Outcome.PASSED);
        }
        return false;
    }
}
