package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.capability.api.VerificationCapability.Failed;
import com.walpro.autobuilder.capability.api.VerificationCapability.NotMeasured;
import com.walpro.autobuilder.capability.api.VerificationCapability.Observed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Passed;
import com.walpro.autobuilder.capability.api.VerificationCapability.Suite;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.run.build.BuildOutcome;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The built-in verifier's tests check: the project's test command run on a tree, its output and its per-test reports
 * read. Which tests are in the tree, the services they need and what their result is compared with are the test
 * gate's ({@link TestRunGate}).
 */
@Slf4j
@Component
public class SuiteRunner {

    /**
     * Surefire/JUnit failure marker lines, e.g. {@code com.example.FooTest.bar()  ... <<< FAILURE!}.
     * Tolerates the runner's leading severity tag ({@code [ERROR] com.example.FooTest.bar ... <<< ERROR!})
     * — without it, run 6 (2026-07-03) injected work items with a bare tally and no failing-test
     * names, and the model churned blind for 6 gate blocks.
     */
    private static final Pattern FAILED_TEST_LINE =
            Pattern.compile("(?m)^\\s*(?:\\[[A-Z]+\\]\\s*)?([\\w.$]+(?:\\.[\\w$]+\\([^)]*\\))?)\\s+.*<<< (?:FAILURE|ERROR)!");

    private static final Pattern TESTS_RUN_SUMMARY =
            Pattern.compile("Tests run:\\s*(\\d+),\\s*Failures:\\s*(\\d+),\\s*Errors:\\s*(\\d+)");

    private static final Pattern NO_TESTS = Pattern.compile("(?i)no tests to run|Tests run:\\s*0\\b");

    private static final int MAX_NAMED_FAILURES = 5;

    /** A compiler error line, {@code <file>.java:[line,col] message}, as the build tool reports it. */
    private static final Pattern COMPILER_ERROR = Pattern.compile("(?m)^\\s*(?:\\[[A-Z]+\\]\\s*)?(\\S+\\.java):\\[(\\d+),\\d+\\]\\s*(.*)$");
    /** The detail lines the compiler prints under an error: the symbol it could not find and where. */
    private static final Pattern COMPILER_DETAIL = Pattern.compile("^\\s*(?:\\[[A-Z]+\\]\\s*)?((?:symbol|location|required|found|reason):.*)$");
    private static final int MAX_COMPILE_ERRORS = 6;
    private static final String TESTS_DID_NOT_COMPILE = "the tests do not compile, so none ran";

    private static final int MAX_ROOT_CAUSES = 3;
    static final int MAX_CAUSE_LENGTH = 300;

    /**
     * T4-EA: the row a failing parameterized invocation ran with is bounded apart from its message.
     * Under one shared cap the row filled it: field run 2026-09-28_15-38-46 showed the row and cut
     * the message -- what the code returned -- off entirely.
     */
    static final int MAX_INPUT_LENGTH = 400;

    private final String testCommand;
    private final BuildTool buildExecutor;

    public SuiteRunner(
            // The command that runs the target project's tests.
            @Value("${autobuilder.build.test-gate.command:mvn test}") String testCommand,
            BuildTool buildExecutor) {
        this.testCommand = testCommand;
        this.buildExecutor = buildExecutor;
    }

    /** Runs the tests of the tree in {@code root} and says how they went. */
    VerificationCapability.Answer run(Path root, String cycleId) {
        long startedAt = System.currentTimeMillis();
        BuildOutcome outcome = buildExecutor.executeIn(root.toString(), cycleId, testCommand);
        return switch (outcome.result()) {
            case COMPILE_OK -> new Passed(Observed.of(suiteOf(root, startedAt)));
            case COMPILE_ERROR -> failed(root, startedAt, outcome);
            case TIMEOUT -> new Failed(suiteDidNotFinish(root, startedAt, outcome.durationMs()), List.of(), true, null,
                    Observed.of(new Suite(Suite.Run.UNFINISHED, List.of())));
            default -> new NotMeasured("the test run ended " + outcome.result());
        };
    }

    private static VerificationCapability.Answer failed(Path root, long startedAt, BuildOutcome outcome) {
        String plain = BuildErrorClassifier.ANSI_ESCAPE.matcher(
                outcome.stderrTail() == null ? "" : outcome.stderrTail()).replaceAll("");
        if (NO_TESTS.matcher(plain).find() && !plain.contains("<<< FAILURE!") && !plain.contains("<<< ERROR!")) {
            return new Passed(Observed.of(new Suite(Suite.Run.UNREPORTED, List.of())));
        }
        String uncompiled = testsDoNotCompile(plain, root.toString());
        if (uncompiled != null) return new Failed(uncompiled, outcome.errorFiles(), false);
        var causes = rootCausesFromReports(root);
        String summary = summarise(plain);
        if (!causes.isEmpty()) {
            summary += "; root cause(s): " + String.join(" | ", causes);
        }
        return new Failed(summary, outcome.errorFiles(), true, null, Observed.of(suiteOf(root, startedAt)));
    }

    private static Suite suiteOf(Path root, long startedAt) {
        return SurefireReports.ofRun(root, startedAt).map(SurefireReports::toSuite)
                .orElseGet(() -> new Suite(Suite.Run.UNREPORTED, List.of()));
    }

    /**
     * T6-T: "the suite did not finish" with what is known of where: the test classes that wrote a report in this
     * run finished; the ones that did not are where a test hangs or loops.
     */
    private static String suiteDidNotFinish(Path out, long startedAt, long durationMs) {
        java.util.TreeSet<String> all = new java.util.TreeSet<>();
        for (Path tests : ProjectLayout.underEveryModule(out, "src/test/java")) {
            try (Stream<Path> walk = Files.walk(tests)) {
                walk.filter(p -> p.toString().endsWith("Test.java") || p.toString().endsWith("Tests.java"))
                        .forEach(p -> all.add(p.getFileName().toString().replace(".java", "")));
            } catch (Exception e) {
                // no test sources readable: the message says only that the suite did not finish
            }
        }
        java.util.TreeSet<String> finished = new java.util.TreeSet<>();
        for (Path reports : SurefireReports.TEST_REPORT_DIRS.stream().flatMap(d -> ProjectLayout.underEveryModule(out, d).stream()).toList()) {
            if (!Files.isDirectory(reports)) continue;
            try (Stream<Path> files = Files.list(reports)) {
                files.filter(p -> p.toString().endsWith(".txt")).forEach(p -> {
                    try {
                        if (Files.getLastModifiedTime(p).toMillis() >= startedAt) {
                            String n = p.getFileName().toString().replace(".txt", "");
                            finished.add(n.substring(n.lastIndexOf('.') + 1));
                        }
                    } catch (Exception ignored) {
                        // an unreadable report counts as not finished
                    }
                });
            } catch (Exception ignored) {
                // no reports: nothing finished
            }
        }
        java.util.TreeSet<String> never = new java.util.TreeSet<>(all);
        never.removeAll(finished);
        StringBuilder sb = new StringBuilder("the suite did not finish within ").append(durationMs / 1000)
                .append(" s and was stopped -- a test hangs or loops forever");
        if (!never.isEmpty()) sb.append("; never finished: ").append(String.join(", ", never));
        if (!finished.isEmpty()) sb.append("; finished: ").append(String.join(", ", finished));
        return sb.toString();
    }

    /**
     * T6-T: "the tests do not compile" with the compiler's errors -- file relative to the project, line,
     * message and the symbol/location lines under it -- or null when the output carries a test tally (the
     * tests ran) or no compiler error.
     */
    static String testsDoNotCompile(String plain, String projectRoot) {
        if (plain == null || TESTS_RUN_SUMMARY.matcher(plain).find()) return null;
        String root = projectRoot == null ? "" : projectRoot.replace('\\', '/');
        if (!root.isEmpty() && !root.endsWith("/")) root += "/";
        List<String> errors = new ArrayList<>();
        String[] lines = plain.split("\\R");
        for (int i = 0; i < lines.length && errors.size() < MAX_COMPILE_ERRORS; i++) {
            Matcher m = COMPILER_ERROR.matcher(lines[i]);
            if (!m.matches()) continue;
            String file = m.group(1).replace('\\', '/');
            if (!root.isEmpty() && file.startsWith(root)) file = file.substring(root.length());
            StringBuilder e = new StringBuilder(file).append(':').append(m.group(2)).append(": ").append(m.group(3).strip().replaceAll(";$", ""));
            for (int j = i + 1; j < lines.length; j++) {
                Matcher d = COMPILER_DETAIL.matcher(lines[j]);
                if (!d.matches()) break;
                e.append("; ").append(d.group(1).replaceAll("\\s+", " ").strip());
            }
            if (!errors.contains(e.toString())) errors.add(e.toString());
        }
        if (errors.isEmpty()) return null;
        return TESTS_DID_NOT_COMPILE + " -- " + String.join(" | ", errors);
    }

    /**
     * Deepest {@code Caused by:} line per test-report file (the root of each failure's chain),
     * deduplicated across tests, capped at {@value #MAX_ROOT_CAUSES} distinct causes. Empty when
     * no reports exist (e.g. the failure happened before any test ran) — never blocks on a read
     * error.
     */
    private static List<String> rootCausesFromReports(Path root) {
        List<String> causes = new ArrayList<>();
        QuotedOutput quoted = new QuotedOutput(root);
        for (Path reportDir : SurefireReports.TEST_REPORT_DIRS.stream()
                .flatMap(d -> ProjectLayout.underEveryModule(root, d).stream()).toList()) {
            if (!Files.isDirectory(reportDir)) continue;
            try (Stream<Path> files = Files.list(reportDir)) {
                files.filter(p -> p.toString().endsWith(".txt")).sorted().forEach(report -> {
                    try {
                        List<String> lines = Files.readAllLines(report);
                        String deepest = null;
                        for (String line : lines) {
                            String t = line.strip();
                            if (t.startsWith("Caused by:")) {
                                deepest = t.substring("Caused by:".length()).strip();
                            }
                        }
                        String reportName = report.getFileName().toString();
                        String testClass = reportName.substring(0, reportName.length() - ".txt".length());
                        List<String> found = deepest != null ? List.of(crop(deepest, MAX_CAUSE_LENGTH))
                                : failureLines(lines, root, testClass);
                        for (String cause : found.stream().map(quoted::withoutMachinePaths).toList()) {
                            if (!causes.contains(cause)) {
                                causes.add(cause);
                            }
                        }
                    } catch (IOException e) {
                        log.debug("T4-AN-2: could not read test report {} ({})", report, e.getMessage());
                    }
                });
            } catch (IOException e) {
                log.debug("T4-AN-2: could not list test reports in {} ({})", reportDir, e.getMessage());
            }
        }
        return causes.size() > MAX_ROOT_CAUSES ? causes.subList(0, MAX_ROOT_CAUSES) : causes;
    }

    /**
     * T4-CQ: a failed assertion has no {@code Caused by:} chain -- its message IS the failure, on
     * the line after the test's {@code <<< FAILURE!} header, and it carries the value the code
     * actually returned. Structdiff run 2026-09-24_23-33-41 spent 24 minutes repairing six tests
     * that each said {@code expected: <Foo> but was: <com/example/Foo.java>}, and no prompt ever
     * showed that line: the repair item named the tests and nothing else. One line per failing
     * test, led by its method name.
     */
    private static List<String> failureLines(List<String> lines, Path projectRoot, String testClass) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            String header = lines.get(i);
            if (header.startsWith("Tests run:")
                    || !(header.contains("<<< FAILURE!") || header.contains("<<< ERROR!"))) continue;
            String message = lines.get(i + 1).strip();
            if (message.isEmpty() || message.startsWith("at ")) continue;
            String test = header.split("\\s+--\\s+|\\s+Time elapsed", 2)[0].strip();
            test = test.substring(test.lastIndexOf('.') + 1);
            // T4-EA: one invocation of a parameterized test is named by its index alone; the row it
            // ran with is the fact a repair needs, so it replaces the parameter types in the name.
            Optional<String> input = ParameterizedCaseInput.of(projectRoot, testClass, test);
            if (input.isPresent()) {
                test = test.replaceFirst("\\(.*\\)(?=\\[\\d+]$)", "")
                        + " (" + ParameterizedCaseInput.LABEL + crop(input.get(), MAX_INPUT_LENGTH) + ")";
            }
            String line = test.isEmpty() ? message : test + ": " + message;
            int bound = MAX_CAUSE_LENGTH + (input.isPresent() ? Math.min(input.get().length(), MAX_INPUT_LENGTH) : 0);
            out.add(crop(line, bound));
        }
        return out;
    }

    private static String crop(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** Failing-test names (capped) + run summary — feeds a subgoal description. */
    private static String summarise(String plainOutput) {
        List<String> failed = new ArrayList<>();
        Matcher m = FAILED_TEST_LINE.matcher(plainOutput);
        while (m.find() && failed.size() < MAX_NAMED_FAILURES) {
            failed.add(m.group(1));
        }
        Matcher s = TESTS_RUN_SUMMARY.matcher(plainOutput);
        String tally = null;
        while (s.find()) tally = s.group(0); // last summary line is the aggregate
        StringBuilder sb = new StringBuilder("test suite failing");
        if (tally != null) sb.append(" (").append(tally).append(")");
        if (!failed.isEmpty()) sb.append(": ").append(String.join(", ", failed));
        return sb.toString();
    }
}
