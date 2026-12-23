package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.port.CapabilityRunner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.build.TestRunReport;
/**
 * T4-AN-2: the test-run gate executes the project's own tests once at the completion edge.
 * Fixture shapes mirror the 2026-06-12 18:00 fulfilled artifact, whose 4 test files compiled
 * clean and failed 7+ tests at runtime — invisible to every compile-level mechanism.
 */
class TestRunGateTest {

    private final BuildExecutor buildExecutor = mock(BuildExecutor.class);

    /** The project; its published tree is {@code output/}. The gate runs the suite in a copy of it. */
    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path base;

    private static final CapabilityRunner.Scope FOR_CANDIDATE = new CapabilityRunner.Scope("candidate", List.of("goal-1"));

    /** Stands for the copy's root in compiler output a stub writes: the compiler names files absolutely. */
    private static final String ROOT = "{root}";

    @org.junit.jupiter.api.BeforeEach
    void publishedTree() throws java.io.IOException {
        java.nio.file.Files.createDirectories(out());
        java.nio.file.Files.writeString(out().resolve("pom.xml"), "<project/>");
        org.mockito.Mockito.lenient().when(buildExecutor.resolveWorkingDir(base.toString())).thenReturn(out().toString());
    }

    private java.nio.file.Path out() {
        return base.resolve("output");
    }

    private TestRunGate gate(boolean enabled) {
        TestRunGate g = new TestRunGate(enabled, "mvn test", buildExecutor);
        g.setFileBasePath(base.toString());
        StagedTestTree staged = mock(StagedTestTree.class);
        org.mockito.Mockito.lenient().when(staged.roles()).thenReturn(TestBuildToolRegistry.classifier());
        g.setStagedTests(staged);
        return g;
    }

    /** The suite's run in the copy: {@code answer} gets the copy's root. */
    private void stubRun(java.util.function.Function<java.nio.file.Path, BuildOutcome> answer) {
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(anyString(), any(), eq("mvn test")))
                .thenAnswer(call -> answer.apply(java.nio.file.Path.of(call.getArgument(0, String.class))));
    }

    private void stubOutcome(BuildResult result, String tail) {
        stubRun(root -> new BuildOutcome(result, tail.replace(ROOT, root.toString()), 2000L, "mvn test", "c"));
    }

    private static java.nio.file.Path reports(java.nio.file.Path root) throws java.io.IOException {
        return java.nio.file.Files.createDirectories(root.resolve("target/surefire-reports"));
    }

    /** A report file written during the run (after it started, as the reader requires). */
    private static void report(java.nio.file.Path dir, String name, String text) throws java.io.IOException {
        java.nio.file.Path f = java.nio.file.Files.writeString(dir.resolve(name), text);
        java.nio.file.Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 1_000));
    }

    @Test
    void candidateSuiteUsesItsOwnRootWithoutReplacingTheLiveObservation(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path candidate) {
        stubOutcome(BuildResult.TIMEOUT, "");
        TestRunGate gate = gate(true);
        assertThat(gate.verifyTestsPass("live")).isPresent();
        when(buildExecutor.executeIn(candidate.toString(), "candidate", "mvn test"))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "mvn test", "candidate"));
        var authority = mock(DerivedTestAuthority.class);
        org.springframework.test.util.ReflectionTestUtils.setField(gate, "derivedTestAuthority", authority);

        var suite = gate.runOnCandidate(candidate, FOR_CANDIDATE, false);

        assertThat(suite.build().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(suite.blocker()).isEmpty();
        assertThat(gate.lastRunTimedOut()).isTrue();
        verify(authority).restoreInto(candidate);
        verify(buildExecutor).executeIn(candidate.toString(), "candidate", "mvn test");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void directSuiteObservationNeedsARealReportAndUnchangedInputs(boolean mutatesInput,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path candidate) throws Exception {
        var test = candidate.resolve("src/test/java/ExampleTest.java");
        java.nio.file.Files.createDirectories(test.getParent());
        java.nio.file.Files.writeString(test, "test inputs");
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(candidate.toString(), "candidate", "mvn test")).thenAnswer(call -> {
            var reports = java.nio.file.Files.createDirectories(candidate.resolve("target/surefire-reports"));
            var report = java.nio.file.Files.writeString(reports.resolve("TEST-ExampleTest.xml"), """
                    <testsuite name="ExampleTest" tests="1" failures="0" errors="0" skipped="0">
                      <testcase classname="ExampleTest" name="passes"/>
                    </testsuite>
                    """);
            java.nio.file.Files.setLastModifiedTime(report, java.nio.file.attribute.FileTime.from(
                    java.time.Instant.now().plusSeconds(2)));
            if (mutatesInput) java.nio.file.Files.writeString(test, "changed by build");
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "mvn test", "candidate");
        });

        var observed = gate(true).runOnCandidate(candidate, FOR_CANDIDATE, true, TestBuildToolRegistry.classifier());

        assertThat(observed.measuredPass()).isTrue();
        if (mutatesInput) assertThat(observed.verifiedInputs()).isEmpty();
        else assertThat(observed.verifiedInputs()).containsOnlyKeys("src/test/java/ExampleTest.java");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void suiteWitnessRecordsPlacedTestsSeparatelyAndDetectsTheirMutation(boolean mutatesClaim,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path project) throws Exception {
        var candidate = java.nio.file.Files.createDirectories(project.resolve("candidate"));
        var own = candidate.resolve("src/test/java/ExampleTest.java");
        java.nio.file.Files.createDirectories(own.getParent());
        java.nio.file.Files.writeString(own, "test inputs");
        var claims = new ClaimTests(project.toString());
        claims.write("org/x/EarnedK1Test.java", "class EarnedK1Test {}");
        claims.write("ExampleTest.java", "test inputs");
        var authority = mock(DerivedTestAuthority.class);
        org.mockito.Mockito.doAnswer(call -> java.nio.file.Files.writeString(
                candidate.resolve("src/test/java/RestoredTest.java"), "restored")).when(authority).restoreInto(candidate);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(candidate.toString(), "candidate", "mvn test")).thenAnswer(call -> {
            assertThat(candidate.resolve("src/test/java/org/x/EarnedK1Test.java")).exists();
            if (mutatesClaim) java.nio.file.Files.writeString(
                    candidate.resolve("src/test/java/org/x/EarnedK1Test.java"), "changed");

            var reports = java.nio.file.Files.createDirectories(candidate.resolve("target/surefire-reports"));
            var report = java.nio.file.Files.writeString(reports.resolve("TEST-ExampleTest.xml"), """
                    <testsuite name="ExampleTest" tests="1" failures="0" errors="0" skipped="0">
                      <testcase classname="ExampleTest" name="passes"/>
                    </testsuite>
                    """);
            java.nio.file.Files.setLastModifiedTime(report, java.nio.file.attribute.FileTime.from(
                    java.time.Instant.now().plusSeconds(2)));
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "mvn test", "candidate");
        });
        var before = CompileProbeWorkspace.inputDigests(candidate, TestBuildToolRegistry.classifier());
        var gate = gate(true);
        gate.setClaimTests(claims);
        org.springframework.test.util.ReflectionTestUtils.setField(gate, "derivedTestAuthority", authority);

        var observed = gate.runOnCandidate(candidate, FOR_CANDIDATE, true, TestBuildToolRegistry.classifier());

        assertThat(observed.measuredPass()).isTrue();
        assertThat(own).hasContent("test inputs");
        assertThat(candidate.resolve("src/test/java/org/x/EarnedK1Test.java")).doesNotExist();
        if (mutatesClaim) {
            assertThat(observed.verifiedInputs()).isEmpty();
            assertThat(observed.placedInputs()).isEmpty();
            assertThat(observed.ranOn(before)).isFalse();
            return;
        }
        assertThat(observed.placedInputs()).containsOnly(
                org.assertj.core.api.Assertions.entry("src/test/java/org/x/EarnedK1Test.java",
                        com.walpro.autobuilder.util.HashingUtils.hashSha256("class EarnedK1Test {}")));
        assertThat(observed.verifiedInputs()).containsOnlyKeys(
                "src/test/java/ExampleTest.java", "src/test/java/RestoredTest.java");
        assertThat(CompileProbeWorkspace.inputDigests(candidate, TestBuildToolRegistry.classifier()))
                .isEqualTo(observed.verifiedInputs());
        assertThat(observed.ranOn(before)).isTrue();
        assertThat(observed.ranOn(Map.of("src/test/java/ExampleTest.java", "another digest"))).isFalse();
        assertThat(observed.ranOn(Map.of())).isFalse();
    }

    @Test
    void candidateWithRequiredButMissingTestsIsBlockedBeforeTheBuild(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path candidate) {
        when(buildExecutor.isEnabled()).thenReturn(true);

        assertThat(gate(true).runOnCandidate(candidate, FOR_CANDIDATE, true).blocker())
                .hasValueSatisfying(reason -> assertThat(reason).contains("requires automated tests"));
        verify(buildExecutor, org.mockito.Mockito.never()).executeIn(any(), any(), any());
    }

    @Test
    void theProjectsServicesAreStartedAroundItsTestsAndRemovedAfter() {
        // T4-EO: tests start the project too; they get the services every other start of it gets.
        var containers = mock(com.walpro.autobuilder.core.services.ServiceContainers.class);
        var started = mock(com.walpro.autobuilder.core.services.ServiceContainers.Started.class);
        when(containers.startFresh(any())).thenReturn(started);
        stubOutcome(BuildResult.COMPILE_OK, "Tests run: 7, Failures: 0, Errors: 0, Skipped: 0");
        TestRunGate g = gate(true);
        g.setServiceContainers(containers);

        assertThat(g.verifyTestsPass("cycle-1")).isEmpty();

        var order = org.mockito.Mockito.inOrder(containers, buildExecutor, started);
        order.verify(containers).startFresh(any());
        order.verify(buildExecutor).executeIn(anyString(), any(), eq("mvn test"));
        order.verify(started).close();
    }

    @Test
    void claimTestsSitInTheTreeForTheRunOnly() throws Exception {
        ClaimTests tests = new ClaimTests(base.toString());
        tests.write("org/x/EarnedK1Test.java", "class EarnedK1Test {}");
        java.nio.file.Path tree = out();
        boolean[] thereDuringTheRun = {false};
        stubRun(root -> {
            thereDuringTheRun[0] = java.nio.file.Files.exists(root.resolve("src/test/java/org/x/EarnedK1Test.java"));
            return new BuildOutcome(BuildResult.COMPILE_OK, "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0", 10L, "mvn test", "c");
        });
        TestRunGate g = gate(true);
        g.setClaimTests(tests);

        assertThat(g.verifyTestsPass("cycle-1")).isEmpty();

        assertThat(thereDuringTheRun[0]).isTrue();
        assertThat(tree.resolve("src")).doesNotExist();
    }

    @Test
    void whenItsServicesCannotBeStartedTheTestsAreNotRunAndNothingIsSaidAboutTheProject() {
        var containers = mock(com.walpro.autobuilder.core.services.ServiceContainers.class);
        var started = mock(com.walpro.autobuilder.core.services.ServiceContainers.Started.class);
        when(started.failed()).thenReturn(true);
        when(started.why()).thenReturn("port 3306 is already in use by something else");
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(containers.startFresh(any())).thenReturn(started);
        TestRunGate g = gate(true);
        g.setServiceContainers(containers);

        assertThat(g.verifyTestsPass("cycle-1")).isEmpty();
        verify(buildExecutor, never()).executeIn(anyString(), any(), anyString());
    }

    @Test
    void failingSuite_returnsBlockerNamingFailedTests_andEmitsAttemptEvent() {
        BehaviourLogger behaviourLogger = mock(BehaviourLogger.class);
        stubOutcome(BuildResult.COMPILE_ERROR, """
                Tests run: 5, Failures: 5, Errors: 0, Skipped: 0, Time elapsed: 0.005 sec <<< FAILURE!
                com.example.library.model.MemberServiceTest.testCreateMemberWithUniqueEmail()  Time elapsed: 0.003 sec  <<< FAILURE!
                com.example.library.model.MemberServiceTest.testGetMemberById()  Time elapsed: 0 sec  <<< FAILURE!
                Tests run: 7, Failures: 7, Errors: 0
                """);
        TestRunGate g = gate(true);
        g.setBehaviourLogger(behaviourLogger);

        Optional<String> blocker = g.verifyTestsPass("cycle-3");

        assertThat(blocker).isPresent();
        assertThat(blocker.get())
                .contains("test suite failing")
                .contains("Tests run: 7, Failures: 7")
                .contains("MemberServiceTest.testCreateMemberWithUniqueEmail");
        verify(behaviourLogger).buildFixAttempt(eq("cycle-3"), eq("test-gate"), eq(0), eq(null),
                eq(null), eq(null), eq(List.of()), eq("COMPILE_ERROR"), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void failingSuite_severityTaggedLines_stillNameTheFailedTests() {
        // Run 6 (2026-07-03): the runner prefixes failure lines with a severity tag; the gate
        // injected a bare tally ("Errors: 4") with no test names and the model churned blind.
        stubOutcome(BuildResult.COMPILE_ERROR, """
                [ERROR] com.example.library.model.MemberControllerTest.testCreateMemberWithValidData -- Time elapsed: 0.016 s <<< ERROR!
                [ERROR] Tests run: 4, Failures: 0, Errors: 4, Skipped: 0
                """);

        Optional<String> blocker = gate(true).verifyTestsPass("c");

        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("MemberControllerTest.testCreateMemberWithValidData");
    }

    @Test
    void failingSuite_deepestReportedCause_appendedToBlocker() {
        // Run 6's repairable fact ('No qualifying bean of type BookRepository') lived only in the
        // per-test reports — the blocker must carry each failure chain's deepest cause, deduped.
        String trace = """
                -------------------------------------------------------------------------------
                Test set: com.example.library.model.BooksControllerTest
                -------------------------------------------------------------------------------
                java.lang.IllegalStateException: Failed to load ApplicationContext
                Caused by: org.springframework.beans.factory.UnsatisfiedDependencyException: Error creating bean with name 'bookController'
                Caused by: org.springframework.beans.factory.NoSuchBeanDefinitionException: No qualifying bean of type 'com.example.library.model.BookRepository' available
                """;
        stubRun(root -> {
            try {
                report(reports(root), "com.example.library.model.BooksControllerTest.txt", trace);
                report(reports(root), "com.example.library.model.MemberControllerTest.txt", trace);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_ERROR,
                    "[ERROR] Tests run: 4, Failures: 0, Errors: 4, Skipped: 0", 2000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);

        Optional<String> blocker = g.verifyTestsPass("c");

        assertThat(blocker).isPresent();
        assertThat(blocker.get())
                .contains("root cause(s):")
                .contains("No qualifying bean of type 'com.example.library.model.BookRepository'");
        // Deduped across the two report files: the cause appears once.
        assertThat(blocker.get().split("No qualifying bean", -1)).hasSize(2);
        // The deepest cause, not the intermediate wrapper, is what gets surfaced.
        assertThat(blocker.get()).doesNotContain("bookController");
    }

    @Test
    void failingSuite_assertionMessage_carriesTheObservedValue() {
        // T4-CQ structdiff run 3: an assertion failure has no 'Caused by:', so the observed value
        // ('but was: <...>') never reached the repair item and six tests were repaired blind.
        String text = """
                -------------------------------------------------------------------------------
                Test set: com.example.widget.WidgetParserTest
                -------------------------------------------------------------------------------
                Tests run: 2, Failures: 2, Errors: 0, Skipped: 0, Time elapsed: 0.1 s <<< FAILURE! -- in com.example.widget.WidgetParserTest
                com.example.widget.WidgetParserTest.parseNamesTheRoot -- Time elapsed: 0.02 s <<< FAILURE!
                org.opentest4j.AssertionFailedError: expected: <Gadget> but was: <shop/Gadget.src>
                \tat org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:151)
                com.example.widget.WidgetParserTest.parseCountsParts -- Time elapsed: 0.01 s <<< FAILURE!
                org.opentest4j.AssertionFailedError: expected: <3> but was: <4>
                \tat org.junit.jupiter.api.AssertionFailureBuilder.build(AssertionFailureBuilder.java:151)
                """;
        stubRun(root -> {
            try {
                report(reports(root), "com.example.widget.WidgetParserTest.txt", text);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_ERROR,
                    "[ERROR] Tests run: 2, Failures: 2, Errors: 0, Skipped: 0", 2000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);

        Optional<String> blocker = g.verifyTestsPass("c");

        assertThat(blocker).isPresent();
        assertThat(blocker.get())
                .contains("parseNamesTheRoot: org.opentest4j.AssertionFailedError: expected: <Gadget> but was: <shop/Gadget.src>")
                .contains("parseCountsParts: org.opentest4j.AssertionFailedError: expected: <3> but was: <4>")
                .doesNotContain("Tests run: 2, Failures: 2, Errors: 0, Skipped: 0, Time elapsed")
                .doesNotContain("AssertionFailureBuilder");
    }

    @Test
    void failingSuite_aParameterizedInvocation_carriesTheRowItRanWith() throws java.io.IOException {
        // T4-EA receiver-questions A/B: "[10] failed: Expecting Optional to contain a value" reached
        // every prompt, and the row [10] ran with -- the fact the fix turned on -- reached none.
        java.nio.file.Path test = base.resolve("output/src/test/java/org/sample/quill/InkTest.java");
        java.nio.file.Files.createDirectories(test.getParent());
        java.nio.file.Files.writeString(test, """
                package org.sample.quill;
                class InkTest {
                    @ParameterizedTest @CsvSource({"blue, Nib", "green, Map<String,Nib>, %s"})
                    void dries(String colour, String type, String note) {}
                }
                """.formatted("a long note ".repeat(30)));
        stubRun(root -> {
            try {
                report(reports(root), "org.sample.quill.InkTest.txt", """
                        Tests run: 2, Failures: 1, Errors: 0, Skipped: 0, Time elapsed: 0.1 s <<< FAILURE! -- in org.sample.quill.InkTest
                        org.sample.quill.InkTest.dries(String, String, String)[2] -- Time elapsed: 0.02 s <<< FAILURE!
                        java.lang.AssertionError: Expecting Optional to contain a value but it was empty.
                        """);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_ERROR,
                    "[ERROR] Tests run: 2, Failures: 1, Errors: 0, Skipped: 0", 2000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);

        String blocker = g.verifyTestsPass("c").orElseThrow();

        assertThat(blocker).contains("dries[2] (" + ParameterizedCaseInput.LABEL + "green, Map<String,Nib>, a long note")
                .as("a long row does not crowd out what the code returned (field run 2026-09-28_15-38-46)")
                .contains("): java.lang.AssertionError: Expecting Optional to contain a value but it was empty.");
    }

    @Test
    void theSameFailingSetReadsTheSameSignatureAcrossRuns() {
        TestRunReport a = new TestRunReport(5, 2, 0, 0, List.of(
                new TestRunReport.Failure("org.ink.QuillTest", "dries(String, Map)[10]", TestRunReport.Outcome.FAILED, "expected 3"),
                new TestRunReport.Failure("org.ink.InkTest", "refusesEmptyWell", TestRunReport.Outcome.FAILED, "was 5")), Map.of());
        TestRunReport b = new TestRunReport(5, 2, 0, 0, List.of(
                new TestRunReport.Failure("org.ink.InkTest", "refusesEmptyWell", TestRunReport.Outcome.FAILED, "was 7"),
                new TestRunReport.Failure("org.ink.QuillTest", "dries(String, Map)[10]", TestRunReport.Outcome.FAILED, "expected 4")), Map.of());

        assertThat(TestRunGate.failingSignature(a)).isEqualTo(TestRunGate.failingSignature(b))
                .contains("the same tests keep failing: InkTest.refusesEmptyWell, QuillTest.dries[10]");
        assertThat(TestRunGate.failingSignature(new TestRunReport(3, 0, 0, 0, List.of(), Map.of()))).isEmpty();
    }

    @Test
    void aFailingRunIsReportedToTheStuckLayer() throws Exception {
        java.nio.file.Files.createDirectories(out().resolve("src/main/java"));
        java.nio.file.Files.writeString(out().resolve("src/main/java/Quill.java"), "class Quill {}");
        stubRun(root -> {
            try {
                report(reports(root), "TEST-org.ink.QuillTest.xml",
                        "<testsuite><testcase classname=\"org.ink.QuillTest\" name=\"dries\"><failure message=\"expected 3\"/></testcase></testsuite>");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_ERROR,
                    "org.ink.QuillTest.dries -- Time elapsed: 0.1 s <<< FAILURE!\n[ERROR] Tests run: 1, Failures: 1, Errors: 0, Skipped: 0",
                    2000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);
        com.walpro.autobuilder.core.stuck.StuckLayer layer = mock(com.walpro.autobuilder.core.stuck.StuckLayer.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.walpro.autobuilder.core.stuck.StuckLayer> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(layer);
        org.springframework.test.util.ReflectionTestUtils.setField(g, "stuckLayer", provider);

        g.verifyTestsPass("c");
        verify(layer, never()).report(any(com.walpro.autobuilder.run.StuckObservation.Source.class), anyString(), any());

        // The same set, long enough over the run: reported.
        com.walpro.autobuilder.run.Recurrence longRun = new com.walpro.autobuilder.run.Recurrence(0);
        longRun.observe("the same tests keep failing: QuillTest.dries", 1);
        org.springframework.test.util.ReflectionTestUtils.setField(g, "failingSets", longRun);
        g.verifyTestsPass("c");
        verify(layer).report(eq(com.walpro.autobuilder.run.StuckObservation.Source.TEST_FAILURES),
                eq("the same tests keep failing: QuillTest.dries"), any());
    }

    /**
     * T4-ME: another verifier's answer carries the gate -- its blocker, the tree's baseline and the comparison with a
     * candidate. Only the runs a closure or an acceptance rests on are attempts.
     */
    @Test
    void anotherVerifiersAnswerIsWhatTheGateKeepsAndCompares_andOnlyWhatDecidesIsAnAttempt(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path candidate) {
        java.util.Map<Boolean, VerificationCapability.Answer> answers = Map.of(
                true, failing(test("widens", true), test("dries", true), test("pours", false)),
                false, failing(test("widens", true), test("dries", false), test("pours", false)));
        var verifier = mock(VerificationCapability.class);
        when(verifier.descriptor()).thenReturn(new BuiltInVerifier("", "", buildExecutor, null, null).descriptor());
        when(verifier.execute(any(), any())).thenAnswer(call -> {
            var request = call.getArgument(0, VerificationCapability.Request.class);
            assertThat(request.check()).isEqualTo(VerificationCapability.Check.TESTS);
            return new CapabilityResult.Success<>(answers.get(!request.tree().equals(candidate.toString())), List.of(), Map.of());
        });
        var attempts = new java.util.ArrayList<CapabilityRunner.Scope>();
        var recording = new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(com.walpro.autobuilder.capability.api.Capability<I, O> capability, I request,
                                                  Scope scope, java.util.function.Predicate<O> usable) {
                attempts.add(scope);
                return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
            }
        };
        when(buildExecutor.isEnabled()).thenReturn(true);
        var gate = new TestRunGate(true, "mvn test", buildExecutor, new TreeVerification(verifier, recording));
        gate.setFileBasePath(base.toString());
        var staged = mock(StagedTestTree.class);
        when(staged.roles()).thenReturn(TestBuildToolRegistry.classifier());
        gate.setStagedTests(staged);

        assertThat(gate.runOnTree("look", false)).contains("two of the tests fail");
        assertThat(attempts).isEmpty();
        assertThat(gate.freshReport()).hasValueSatisfying(r -> {
            assertThat(r.run()).isEqualTo(3);
            assertThat(TestRunGate.failingNames(r)).containsExactly("NibTest.dries", "NibTest.widens");
            assertThat(r.failing().get(0).message()).isEqualTo("expected 1 but was 2");
        });

        var closing = new CapabilityRunner.Scope("closing", List.of("root"));
        assertThat(gate.runForClosure(closing, false)).isPresent();
        var suite = gate.runOnCandidate(candidate, FOR_CANDIDATE, false);
        assertThat(attempts).containsExactly(closing, FOR_CANDIDATE);
        assertThat(gate.compareWithTree(suite.report().orElseThrow()).verdict()).isEqualTo("BETTER");
        verify(buildExecutor, never()).executeIn(any(), any(), any());
    }

    private static VerificationCapability.TestCase test(String method, boolean fails) {
        return new VerificationCapability.TestCase("zeta.NibTest", method, fails ? VerificationCapability.TestCase.Outcome.FAILED
                : VerificationCapability.TestCase.Outcome.PASSED, fails ? "expected 1 but was 2" : null, null);
    }

    private static VerificationCapability.Answer failing(VerificationCapability.TestCase... tests) {
        return new VerificationCapability.Failed("two of the tests fail", List.of(), true, null, VerificationCapability.Observed.of(
                new VerificationCapability.Suite(VerificationCapability.Suite.Run.REPORTED, List.of(tests))));
    }

    /** T1-II: a test's root cause names files of the tree by their place in it; what the test saw stays as it was. */
    @Test
    void aFailingTestsCauseNamesNoPathOfTheMachine() {
        stubRun(root -> {
            try {
                report(reports(root), "zeta.NibTest.txt", "Caused by: java.io.IOException: at 2026-12-23 10:00:00 no "
                        + root + "/data/nibs.csv\n");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_ERROR, "Tests run: 1, Failures: 0, Errors: 1", 1L, "mvn test", "c");
        });

        assertThat(gate(true).verifyTestsPass("c").orElseThrow())
                .endsWith("java.io.IOException: at 2026-12-23 10:00:00 no data/nibs.csv");
    }

    @Test
    void passingSuite_returnsEmpty() {
        stubOutcome(BuildResult.COMPILE_OK, "Tests run: 7, Failures: 0, Errors: 0, Skipped: 0");
        assertThat(gate(true).verifyTestsPass("c")).isEmpty();
    }

    @Test
    void noTestsInProject_abstains() {
        // "No tests" is not a failure — smoke-test authoring is separate work.
        stubOutcome(BuildResult.COMPILE_ERROR,
                "[ERROR] No tests to run with the given includes");
        assertThat(gate(true).verifyTestsPass("c")).isEmpty();
    }

    /** T6-T: a timeout is a blocker (the suite did not finish), no longer "no result"; a disabled gate still abstains. */
    @Test
    void aTimeoutIsABlocker_aDisabledGateAbstains() {
        stubOutcome(BuildResult.TIMEOUT, "");
        assertThat(gate(true).verifyTestsPass("c")).hasValueSatisfying(b -> assertThat(b).startsWith("the suite did not finish"));

        org.mockito.Mockito.clearInvocations(buildExecutor);
        assertThat(gate(false).verifyTestsPass("c")).isEmpty();
        verify(buildExecutor, never()).executeIn(any(), any(), any());
    }


    @Test
    void testsRequired_butNoTestSources_blocksWithoutEvenRunningTheSuite() throws Exception {
        // Real main code, zero test sources — the 2026-06-22 vacuous-pass shape.
        java.nio.file.Files.createDirectories(out().resolve("src/main/java/app"));
        java.nio.file.Files.writeString(out().resolve("src/main/java/app/App.java"), "package app; class App {}");
        when(buildExecutor.isEnabled()).thenReturn(true);

        TestRunGate g = gate(true);

        Optional<String> blocker = g.verifyTestsPass("c", true);

        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("requires automated tests").contains("none were authored");
        // The suite is never even invoked — the absence is decided on disk.
        verify(buildExecutor, never()).executeIn(any(), any(), any());
    }

    @Test
    void testsRequired_withTestSourcesPresent_delegatesToSuite() throws Exception {
        java.nio.file.Files.createDirectories(out().resolve("src/test/java/app"));
        java.nio.file.Files.writeString(out().resolve("src/test/java/app/AppTest.java"), "package app; class AppTest {}");
        stubOutcome(BuildResult.COMPILE_OK, "Tests run: 4, Failures: 0, Errors: 0");

        TestRunGate g = gate(true);

        // Tests exist and pass → no blocker (the guard does not fire when sources are present).
        assertThat(g.verifyTestsPass("c", true)).isEmpty();
        verify(buildExecutor).executeIn(anyString(), any(), eq("mvn test"));
    }

    @Test
    void testsNotRequired_noTestSources_unchangedAbstain() {
        // Backward compatibility: when tests are optional, no-tests still abstains (vacuous OK).
        stubOutcome(BuildResult.COMPILE_OK, "");

        TestRunGate g = gate(true);

        assertThat(g.verifyTestsPass("c", false)).isEmpty();
    }
    /**
     * T6-T: tests that do not compile leave no tally and no report -- the compiler's errors are the whole
     * fact, file relative to the project, line, message and the lines under it. Ladder-rows run
     * 2026-10-05_16-22-15 said only "test suite failing" here for an hour.
     */
    @Test
    void testsThatDoNotCompile_areReportedWithTheCompilersErrors_andKeptAsTheLastBlocker() {
        stubOutcome(BuildResult.COMPILE_ERROR, """
                [ERROR] COMPILATION ERROR :
                [ERROR] {root}/src/test/java/zeta/InkwellTest.java:[22,16] constructor Inkwell in record zeta.Inkwell cannot be applied to given types;
                  required: java.lang.String,int,java.lang.Integer
                  found:    java.lang.String,int
                  reason: actual and formal argument lists differ in length
                [ERROR] {root}/src/test/java/zeta/NibTest.java:[9,5] cannot find symbol
                [ERROR]   symbol:   method width(int)
                [ERROR]   location: class zeta.Nib
                [ERROR] Failed to execute goal org.example:compiler:testCompile (default-testCompile) on project quill: Compilation failure
                """);
        TestRunGate g = gate(true);

        String blocker = g.verifyTestsPass("cycle-4").orElseThrow();

        assertThat(blocker).startsWith("the tests do not compile, so none ran")
                .contains("src/test/java/zeta/InkwellTest.java:22: constructor Inkwell in record zeta.Inkwell cannot be applied"
                        + " to given types; required: java.lang.String,int,java.lang.Integer; found: java.lang.String,int;"
                        + " reason: actual and formal argument lists differ in length")
                .contains("src/test/java/zeta/NibTest.java:9: cannot find symbol; symbol: method width(int); location: class zeta.Nib")
                .doesNotContain(base.toString()).doesNotContain("test suite failing");
        assertThat(g.lastBlocker()).contains(blocker);
    }

    /** A run with a tally ran its tests: a failing suite stays a failing suite, not a compile failure. */
    @Test
    void aTallyMeansTheTestsRan_soNoCompileFailureIsReported() {
        assertThat(SuiteRunner.testsDoNotCompile("Tests run: 3, Failures: 1, Errors: 0\n[ERROR] /p/A.java:[1,1] x", "/p")).isNull();
        assertThat(SuiteRunner.testsDoNotCompile("[ERROR] There are test failures.", "/p")).isNull();
    }
    /** T6-T: the tree's test state -- unknown, not compiling, ran -- and a candidate compared with it. */
    @Test
    void theTreesTestStateAndACandidateComparedWithIt() {
        stubOutcome(BuildResult.COMPILE_ERROR, "[ERROR] {root}/src/test/java/zeta/NibTest.java:[9,5] cannot find symbol\n");
        TestRunGate g = gate(true);
        assertThat(g.treeTests()).isEqualTo(TestRunGate.TreeTests.UNKNOWN);
        assertThat(g.compareWithTree(report("NibTest.widens")).verdict()).isEqualTo("UNKNOWN");

        g.runOnTree("c1", false);
        assertThat(g.treeTests()).isEqualTo(TestRunGate.TreeTests.NOT_COMPILING);
        assertThat(g.compareWithTree(report("NibTest.widens", "InkwellTest.pours")).better()).isTrue();

        g.treeRan(report("NibTest.widens", "InkwellTest.pours"));
        assertThat(g.treeTests()).isEqualTo(TestRunGate.TreeTests.RAN);
        assertThat(g.compareWithTree(report("NibTest.widens")).verdict()).isEqualTo("BETTER");
        assertThat(g.compareWithTree(report("NibTest.widens", "QuillTest.dries")).verdict()).as("a trade").isEqualTo("SAME");
        assertThat(g.compareWithTree(report("QuillTest.dries")).verdict()).as("fewer, but one newly broken").isEqualTo("SAME");
        assertThat(g.compareWithTree(report("QuillTest.dries")).fewerFailing()).as("but fewer fail all the same").isTrue();
        assertThat(g.compareWithTree(report("NibTest.widens", "QuillTest.dries")).fewerFailing()).as("a trade").isFalse();
        assertThat(g.compareWithTree(report("NibTest.widens", "InkwellTest.pours", "QuillTest.dries")).verdict()).isEqualTo("WORSE");
    }

    /**
     * T6-T: tests that still do not compile, compared by the test files that do not. Ladder-grind field44: candidates
     * after which a whole specification class compiled were rejected for the rest, and no step was ever kept.
     */
    @Test
    void testsThatStillDoNotCompile_areComparedByTheFilesThatDoNot_andAMergeHandsItsFilesToTheTree() {
        String nib = "src/test/java/zeta/NibTest.java";
        String ink = "src/test/java/zeta/InkwellTest.java";
        String quill = "src/test/java/zeta/QuillTest.java";
        String main = "src/main/java/zeta/Nib.java";
        var runs = new java.util.ArrayDeque<String[]>(List.of(new String[] {nib, ink}, new String[] {nib},
                new String[] {nib, quill}, new String[] {nib, ink}, new String[] {nib, main}, new String[] {nib}, new String[] {nib}));
        stubRun(root -> uncompiled(root, runs.poll()));
        TestRunGate g = gate(true);
        assertThat(g.compareUncompiledWithTree().verdict()).as("tree unknown").isEqualTo("UNKNOWN");

        g.runOnTree("c1", false);
        g.verifyTestsPass("c2");
        TestRunGate.Delta better = g.compareUncompiledWithTree();
        assertThat(better.verdict()).isEqualTo("BETTER");
        assertThat(better.byCompilation()).isTrue();
        assertThat(better.describe()).isEqualTo("1 test file(s) that did not compile do now; 1 still do not (NibTest.java)");

        g.verifyTestsPass("c3");
        assertThat(g.compareUncompiledWithTree().verdict()).as("one compiles, another stops").isEqualTo("WORSE");
        g.verifyTestsPass("c4");
        assertThat(g.compareUncompiledWithTree().verdict()).isEqualTo("SAME");
        g.verifyTestsPass("c5");
        assertThat(g.compareUncompiledWithTree().verdict()).as("its main code does not compile").isEqualTo("UNKNOWN");

        // the better candidate merges: its files are the tree's, and the same files again are no progress
        g.verifyTestsPass("c6");
        g.candidateRan(null);
        g.candidateDidNotCompile();
        g.candidateMerged();
        assertThat(g.treeTests()).isEqualTo(TestRunGate.TreeTests.NOT_COMPILING);
        g.verifyTestsPass("c7");
        assertThat(g.compareUncompiledWithTree().verdict()).isEqualTo("SAME");
    }

    private static BuildOutcome uncompiled(java.nio.file.Path root, String... files) {
        StringBuilder tail = new StringBuilder();
        List<String> absolute = java.util.Arrays.stream(files).map(f -> root.resolve(f).toString()).toList();
        for (String f : absolute) tail.append("[ERROR] ").append(f).append(":[9,5] cannot find symbol\n");
        return new BuildOutcome(BuildResult.COMPILE_ERROR, tail.toString(), 2000L, "mvn test", "c", absolute);
    }

    private static TestRunReport report(String... tests) {
        java.util.List<TestRunReport.Failure> f = java.util.Arrays.stream(tests).map(t -> new TestRunReport.Failure(
                "zeta." + t.substring(0, t.indexOf('.')), t.substring(t.indexOf('.') + 1), TestRunReport.Outcome.FAILED, "x")).toList();
        return new TestRunReport(9, f.size(), 0, 0, f, java.util.Map.of());
    }
    /**
     * T6-T: a run cut at the timeout is a failure that names the classes that never finished, and the classes that
     * did finish are never taken for the suite. Ladder-rows run 2026-10-06_11-50-45: "3 run, 0 failed" from the one
     * finished class confirmed a suite that hung.
     */
    @Test
    void aRunCutAtTheTimeoutIsAFailure_namingWhatNeverFinished_andItsPartialReportIsNotTheSuites() throws Exception {
        java.nio.file.Path tests = out().resolve("src/test/java/zeta");
        java.nio.file.Files.createDirectories(tests);
        java.nio.file.Files.writeString(tests.resolve("InkwellTest.java"), "class InkwellTest {}");
        java.nio.file.Files.writeString(tests.resolve("NibTest.java"), "class NibTest {}");
        stubRun(root -> {
            try {
                report(reports(root), "zeta.InkwellTest.txt",
                        "Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.1 s -- in zeta.InkwellTest\n");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.TIMEOUT, "", 120_000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);

        String blocker = g.verifyTestsPass("cycle-6").orElseThrow();

        assertThat(blocker).startsWith("the suite did not finish within 120 s")
                .contains("hangs or loops forever", "never finished: NibTest", "finished: InkwellTest");
        assertThat(g.lastRunTimedOut()).isTrue();
        assertThat(g.freshReport()).as("the class that finished is not the suite").isEmpty();
        assertThat(g.lastBlocker()).contains(blocker);
    }

    /**
     * T4-EC: a multi-module build writes its reports per module. ledger-import-modules run 2026-10-21_15-48-14 scored
     * 40/40 and never closed: the gate read only the root's target/surefire-reports and so never had a report of the tree.
     */
    @Test
    void aMultiModuleBuildsReportsAreReadFromEveryModule() throws Exception {
        java.nio.file.Path out = out();
        java.nio.file.Files.writeString(out.resolve("pom.xml"),
                "<project><packaging>pom</packaging><modules><module>wick</module><module>lamp</module></modules></project>");
        for (String m : new String[] {"wick", "lamp"}) {
            java.nio.file.Files.createDirectories(out.resolve(m + "/src/test/java/zeta"));
            java.nio.file.Files.writeString(out.resolve(m + "/src/test/java/zeta/" + m + "Test.java"), "class T {}");
            java.nio.file.Files.writeString(out.resolve(m + "/pom.xml"), "<project/>");
            java.nio.file.Files.setLastModifiedTime(out.resolve(m + "/src/test/java/zeta/" + m + "Test.java"),
                    java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        }
        stubRun(root -> {
            try {
                for (String m : new String[] {"wick", "lamp"}) {
                    java.nio.file.Path reports = java.nio.file.Files.createDirectories(root.resolve(m + "/target/surefire-reports"));
                    report(reports, "TEST-zeta." + m + "Test.xml", "<testsuite name=\"zeta." + m + "Test\" tests=\"2\"><testcase classname=\"zeta."
                            + m + "Test\" name=\"a\"/><testcase classname=\"zeta." + m + "Test\" name=\"b\"/></testsuite>");
                }
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1000L, "mvn test", "c");
        });
        TestRunGate g = gate(true);

        g.verifyTestsPass("c");

        TestRunReport report = g.freshReport().orElseThrow();
        assertThat(report.run()).isEqualTo(4);
        assertThat(report.passes()).isTrue();
        assertThat(report.byClass()).containsKeys("zeta.wickTest", "zeta.lampTest");
    }
}
