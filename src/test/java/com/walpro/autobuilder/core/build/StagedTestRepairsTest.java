package com.walpro.autobuilder.core.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.service.FileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StagedTestRepairsTest {
    @TempDir Path project;
    private static final String TEST = "src/test/java/AcceptedTest.java";
    private Path live;
    private BuildExecutor builds;
    private StagedTestTree staged;

    @BeforeEach
    void configure() throws Exception {
        live = Files.createDirectory(project.resolve("output"));
        Files.createDirectories(live.resolve(TEST).getParent());
        Files.writeString(live.resolve(TEST), "old");
        builds = mock(BuildExecutor.class);
        when(builds.isEnabled()).thenReturn(true);
        when(builds.resolveWorkingDir(project.toString())).thenReturn(live.toString());
        var files = new FileService(project.toString(), new ObjectMapper());
        var props = new BuildToolProbeProperties();
        props.setOutputDirectories(Map.of("maven", List.of("target")));
        staged = new StagedTestTree(files, new FileRoleClassifier(props),
                new LegacyMergeObserver(files, new LegacyCandidateObserver(files)), new MergeRollbackService());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void quarantinePreservesLiveTestUntilPackagingSucceeds(boolean succeeds) throws Exception {
        var packages = new PackageGate(true, "package", builds);
        var quarantine = new BrokenTestQuarantine(builds);
        quarantine.setFileBasePath(project.toString());
        quarantine.setStagedTests(staged);
        quarantine.setPackageGate(packages);
        when(builds.executeIn(anyString(), eq("cycle"), eq("package"))).thenAnswer(call -> {
            assertThat(Path.of(call.getArgument(0, String.class)).resolve(TEST)).doesNotExist();
            assertThat(live.resolve(TEST)).hasContent("old");
            assertThat(project.resolve("quarantine")).doesNotExist();
            return outcome(succeeds, "package", "");
        });
        assertThat(quarantine.recordBlockedVisit("root", TEST, "cycle")).isEmpty();
        var moved = quarantine.recordBlockedVisit("root", TEST, "cycle");
        if (succeeds) {
            assertThat(moved).containsExactly(TEST);
            assertThat(live.resolve(TEST)).doesNotExist();
            assertThat(project.resolve("quarantine/cycle").resolve(TEST)).hasContent("old");
        } else {
            assertThat(moved).isEmpty();
            assertThat(live.resolve(TEST)).hasContent("old");
            assertThat(project.resolve("quarantine")).doesNotExist();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void restorationPublishesCompiledTestsAndSurfacesAssertionFailure(boolean testRan) throws Exception {
        var gate = new TestRunGate(true, "test", builds);
        gate.setFileBasePath(project.toString());
        gate.setStagedTests(staged);
        var authority = mock(DerivedTestAuthority.class);
        doAnswer(call -> {
            Files.writeString(call.getArgument(0, Path.class).resolve(TEST), "restored");
            return null;
        }).when(authority).restoreInto(any());
        gate.setDerivedTestAuthority(authority);
        when(builds.executeIn(anyString(), eq("cycle"), eq("test"))).thenAnswer(call -> {
            var tree = Path.of(call.getArgument(0, String.class));
            assertThat(tree.resolve(TEST)).hasContent("restored");
            assertThat(live.resolve(TEST)).hasContent("old");
            if (testRan) {
                var reports = Files.createDirectories(tree.resolve("target/surefire-reports"));
                var report = Files.writeString(reports.resolve("TEST-AcceptedTest.xml"), """
                        <testsuite name="AcceptedTest" tests="1" failures="1" errors="0" skipped="0">
                          <testcase classname="AcceptedTest" name="checksValue"><failure>Wrong value</failure></testcase>
                        </testsuite>
                        """);
                // The gate requires a fresh report even on a filesystem with coarse timestamps.
                Files.setLastModifiedTime(report, java.nio.file.attribute.FileTime.from(
                        java.time.Instant.now().plusSeconds(2)));
            }
            return outcome(false, "test", testRan ? "Tests run: 1, Failures: 1" : TEST + ":[1,1] cannot find symbol");
        });
        assertThat(gate.verifyTestsPass("cycle", true)).isPresent();
        assertThat(live.resolve(TEST)).hasContent(testRan ? "restored" : "old");
        verify(authority, never()).restore();
        verify(builds, never()).execute(anyString(), anyString(), anyString());
    }

    private static BuildOutcome outcome(boolean succeeds, String command, String stderr) {
        return new BuildOutcome(succeeds ? BuildResult.COMPILE_OK : BuildResult.COMPILE_ERROR, stderr, 1, command, "cycle");
    }
}
