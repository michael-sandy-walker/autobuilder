package com.walpro.autobuilder.core.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4-AN-8: the runnable-artifact gate runs the package-level build once at the completion edge
 * and reports a blocker summary on failure. Ground truth (2026-06-12, run-2 artifact): an
 * entry-point-less Spring Boot artifact fails {@code mvn package} with "Unable to find main
 * class" — the build tool, not autobuilder, owns the definition of "packageable".
 */
class PackageGateTest {

    private final BuildExecutor buildExecutor = mock(BuildExecutor.class);

    private PackageGate gate(boolean enabled) {
        PackageGate g = new PackageGate(enabled, "mvn package -DskipTests", buildExecutor);
        g.setFileBasePath("/tmp/project");
        return g;
    }

    @Test
    void packagingFailure_returnsBlockerSummary_andEmitsAttemptEvent() {
        BehaviourLogger behaviourLogger = mock(BehaviourLogger.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(eq("/tmp/project"), eq("cycle-9"), eq("mvn package -DskipTests")))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "[INFO] Building demo\n\u001B[1;31m[ERROR]\u001B[m Failed to execute goal repackage: Unable to find main class\n[ERROR] noise",
                        1234L, "mvn package -DskipTests", "cycle-9"));
        PackageGate g = gate(true);
        g.setBehaviourLogger(behaviourLogger);

        Optional<String> blocker = g.verifyPackageable("cycle-9");

        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("Unable to find main class");
        // ANSI colour codes are stripped — the summary lands in a goal description.
        assertThat(blocker.get()).doesNotContain("\u001B");
        verify(behaviourLogger).buildFixAttempt(eq("cycle-9"), eq("package-gate"), eq(0), eq(null),
                any(), eq(null), eq(List.of()), eq("COMPILE_ERROR"), eq(1234L));
    }

    @Test
    void packagingAndEntryPointChecksUseTheExplicitCandidateTree() throws Exception {
        Path candidate = Files.createDirectory(tempDir.resolve("candidate"));
        Files.writeString(candidate.resolve("pom.xml"), "<project><mainClass>candidate.Missing</mainClass></project>");
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(candidate.toString(), "isolated", "mvn package -DskipTests"))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "mvn package -DskipTests", "isolated"));

        assertThat(gate(true).verifyPackageableIn(candidate, "isolated"))
                .hasValueSatisfying(reason -> assertThat(reason).contains("candidate.Missing"));
        verify(buildExecutor, never()).execute(any(), any(), any());
    }

    @Test
    void packagingClean_returnsEmpty() {
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(any(), any(), any()))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "mvn package -DskipTests", "c"));

        assertThat(gate(true).verifyPackageable("c")).isEmpty();
    }

    @Test
    void candidateObservationDistinguishesARealPassFromATimeout() {
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(tempDir.toString(), "candidate", "mvn package -DskipTests"))
                .thenReturn(new BuildOutcome(BuildResult.TIMEOUT, "", 900L, "", "candidate"),
                        new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "", "candidate"));
        var gate = gate(true);

        assertThat(gate.observePackageableIn(tempDir, "candidate"))
                .isEqualTo(new PackageGate.PackageObservation(BuildResult.TIMEOUT, Optional.empty(), false));
        assertThat(gate.observePackageableIn(tempDir, "candidate"))
                .isEqualTo(new PackageGate.PackageObservation(BuildResult.COMPILE_OK, Optional.empty(), false));
    }

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path tempDir;

    private PackageGate gateOverTempDir() {
        PackageGate g = new PackageGate(true, "mvn package -DskipTests", buildExecutor);
        g.setFileBasePath(tempDir.toString());
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(tempDir.toString())).thenReturn(tempDir.toString());
        when(buildExecutor.execute(any(), any(), any()))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "mvn package -DskipTests", "c"));
        return g;
    }

    // ── T2-FK: the repair is reachable without a build ──────────────────────────

    /** Sources first, archive last, as a real build orders them. */
    private void writeUnrunnableArtifact() throws Exception {
        java.nio.file.Path src = tempDir.resolve("src/main/java/com/demo");
        java.nio.file.Files.createDirectories(src);
        java.nio.file.Files.writeString(src.resolve("Main.java"),
                "package com.demo;\npublic class Main { public static void main(String[] a) {} }\n");
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        writeJar("app.jar", null);
    }

    @Test
    void candidateObservationReportsWhenPackagingRepairedItsInput() throws Exception {
        writeUnrunnableArtifact();
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(tempDir.toString(), "candidate", "mvn package -DskipTests"))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "", "candidate"));

        var observation = gate(true).observePackageableIn(tempDir, "candidate");

        assertThat(observation.buildResult()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(observation.repairedInput()).isTrue();
        assertThat(Files.readString(tempDir.resolve("pom.xml"))).contains("com.demo.Main");
    }

    @Test
    void theRepairAppliesWithoutAnyBuild() throws Exception {
        // T2-FK, the decoupling itself. The repair used to live inside the method that BUILDS, so
        // it could only fire when something chose to package -- and its one per-cycle route
        // abstains whenever the last compile probe failed, which is exactly the state an
        // unrunnable archive lives in. On run 2026-09-21_14-29-16 that route ran ONCE in 24
        // cycles while the loop narrated the defect 51 times over 27 minutes.
        writeUnrunnableArtifact();
        PackageGate g = gateOverTempDir();

        assertThat(g.declareEntryPointIfArchiveCannotRun()).isTrue();

        assertThat(java.nio.file.Files.readString(tempDir.resolve("pom.xml")))
                .contains("com.demo.Main");
        // The point of the whole change: no build was run to get here.
        verify(buildExecutor, never()).execute(any(), any(), any());
    }

    @Test
    void theRepairIsIdempotent_soCallingItEveryCycleWritesOnce() throws Exception {
        // It is now on the per-cycle path, so "already written and awaiting a rebuild" is the
        // common case rather than an edge one: between the write and the next package the jar
        // still carries no entry point, so every later caller asks against the same archive.
        writeUnrunnableArtifact();
        PackageGate g = gateOverTempDir();

        assertThat(g.declareEntryPointIfArchiveCannotRun()).isTrue();
        String afterFirst = java.nio.file.Files.readString(tempDir.resolve("pom.xml"));

        assertThat(g.declareEntryPointIfArchiveCannotRun()).isFalse();
        assertThat(java.nio.file.Files.readString(tempDir.resolve("pom.xml"))).isEqualTo(afterFirst);
    }

    @Test
    void anArchiveThatAlreadyDeclaresAnEntryPoint_isLeftAlone() throws Exception {
        // The cheap abstention the per-cycle path pays in the common case: a directory listing
        // and one manifest read, with the source tree never walked.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        writeJar("app.jar", "com.demo.Main");

        assertThat(gateOverTempDir().declareEntryPointIfArchiveCannotRun()).isFalse();
        assertThat(java.nio.file.Files.readString(tempDir.resolve("pom.xml")))
                .isEqualTo("<project></project>");
    }

    @Test
    void packagingClean_butDeclaredEntryPointMissing_returnsBlocker() throws Exception {
        // 2026-07-02 false completion #2: the loop "resolved" `Unable to find main class` by
        // pinning a nonexistent <mainClass> in the pom — repackage then writes the manifest
        // unverified and the jar dies at launch. The gate must check the declaration.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), """
                <project><build><plugins><plugin>
                  <artifactId>x-maven-plugin</artifactId>
                  <configuration><mainClass>com.example.library.LibraryApplication</mainClass></configuration>
                </plugin></plugins></build></project>
                """);

        Optional<String> blocker = gateOverTempDir().verifyPackageable("c");

        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("com.example.library.LibraryApplication");
        assertThat(blocker.get()).contains("no such class exists");
    }

    @Test
    void packagingClean_declaredEntryPointPresent_returnsEmpty() throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), """
                <project><build><plugins><plugin>
                  <configuration><mainClass> com.example.App </mainClass></configuration>
                </plugin></plugins></build></project>
                """);
        java.nio.file.Path classFile = tempDir.resolve("target/classes/com/example/App.class");
        java.nio.file.Files.createDirectories(classFile.getParent());
        java.nio.file.Files.writeString(classFile, "x");

        assertThat(gateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    @Test
    void packagingClean_noEntryPointDeclaration_returnsEmpty() throws Exception {
        // No declaration = the packaging step's own entry-point search already ran (it fails
        // loudly when nothing is found), so there is nothing extra to verify.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");

        assertThat(gateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    // ── evasion #3: launchable-archive manifest check ─────────────────────────

    private PackageGate markerGateOverTempDir() {
        PackageGate g = new PackageGate(true, "mvn package -DskipTests",
                "spring-boot-maven-plugin", buildExecutor);
        g.setFileBasePath(tempDir.toString());
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(tempDir.toString())).thenReturn(tempDir.toString());
        when(buildExecutor.execute(any(), any(), any()))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "mvn package -DskipTests", "c"));
        return g;
    }

    private void writeJar(String name, String mainClass) throws Exception {
        writeJar(tempDir, name, mainClass);
    }

    private void writeJar(Path directory, String name, String mainClass) throws Exception {
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
        if (mainClass != null) {
            manifest.getMainAttributes().put(java.util.jar.Attributes.Name.MAIN_CLASS, mainClass);
        }
        java.nio.file.Path target = directory.resolve("target");
        java.nio.file.Files.createDirectories(target);
        try (var out = new java.util.jar.JarOutputStream(
                java.nio.file.Files.newOutputStream(target.resolve(name)), manifest)) {
            out.putNextEntry(new java.util.jar.JarEntry("marker.txt"));
            out.write("x".getBytes());
            out.closeEntry();
            // T1-GV: a launchable archive carries the class its manifest starts.
            if (mainClass != null) {
                out.putNextEntry(new java.util.jar.JarEntry(mainClass.replace('.', '/') + ".class"));
                out.closeEntry();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void livePackageBuildUsesAnEntryPointRepairOnlyAfterAFreshStagedArchive(boolean runnable) throws Exception {
        var gate = stagedGate();
        writeUnrunnableArtifact();
        var command = "mvn package -DskipTests";
        when(buildExecutor.executeIn(any(), eq("cycle"), eq(command))).thenAnswer(call -> {
            var workspace = Path.of(call.getArgument(0, String.class));
            assertThat(Files.readString(tempDir.resolve("pom.xml"))).isEqualTo("<project></project>");
            assertThat(Files.readString(workspace.resolve("pom.xml"))).contains("com.demo.Main");
            assertThat(workspace.resolve("target")).doesNotExist();
            var compiled = workspace.resolve("target/classes/com/demo/Main.class");
            Files.createDirectories(compiled.getParent());
            Files.createFile(compiled);
            writeJar(workspace, "app.jar", runnable ? "com.demo.Main" : null);
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, command, "cycle");
        });
        when(buildExecutor.execute(any(), eq("cycle"), eq(command))).thenAnswer(call -> {
            var livePom = Files.readString(tempDir.resolve("pom.xml"));
            if (runnable) {
                assertThat(livePom).contains("com.demo.Main");
                var compiled = tempDir.resolve("target/classes/com/demo/Main.class");
                Files.createDirectories(compiled.getParent());
                Files.createFile(compiled);
                writeJar(tempDir, "app.jar", "com.demo.Main");
                Path evidence = tempDir.getParent().resolve("meta/kernel-shadow");
                try (var reports = Files.list(evidence)) {
                    var report = reports.filter(file -> file.getFileName().toString().startsWith("build-repair-verified-"))
                            .findFirst().orElseThrow();
                    var witness = new ObjectMapper().readTree(report.toFile());
                    assertThat(witness.path("rule").asText()).isEqualTo("archive-entry-point");
                    assertThat(witness.path("inputs").path("pom.xml").asText())
                            .isEqualTo(com.walpro.autobuilder.util.HashingUtils.hashSha256(livePom));
                }
            } else {
                assertThat(livePom).isEqualTo("<project></project>");
                assertThat(tempDir.getParent().resolve("meta/kernel-shadow")).doesNotExist();
            }
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, command, "cycle");
        });

        assertThat(gate.verifyPackageable("cycle")).isEmpty();
        verify(buildExecutor).executeIn(any(), eq("cycle"), eq(command));
        verify(buildExecutor).execute(any(), eq("cycle"), eq(command));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void closureDependencyRepairRequiresSuccessfulPackagingAndKeepsBuildSideEffectsIsolated(boolean compiles)
            throws Exception {
        var gate = stagedGate();
        String original = """
                <project>
                   <dependencies>
                      <dependency><artifactId>spring-boot-starter-web</artifactId></dependency>
                   </dependencies>
                </project>
                """;
        var pom = tempDir.resolve("pom.xml");
        Files.writeString(pom, original);
        when(buildExecutor.executeIn(any(), eq("closure"), any())).thenAnswer(call -> {
            var workspace = Path.of(call.getArgument(0, String.class));
            assertThat(Files.readString(pom)).isEqualTo(original);
            assertThat(Files.readString(workspace.resolve("pom.xml"))).contains("spring-boot-starter-test");
            return new BuildOutcome(compiles ? BuildResult.COMPILE_OK : BuildResult.TIMEOUT, "", 1, "package", "closure");
        });

        assertThat(gate.repairTestDependency("closure")).isEqualTo(compiles);
        if (compiles) assertThat(Files.readString(pom)).contains("spring-boot-starter-test");
        else assertThat(Files.readString(pom)).isEqualTo(original);
        verify(buildExecutor, never()).execute(any(), any(), any());
    }

    private PackageGate stagedGate() throws Exception {
        var projectRoot = tempDir;
        tempDir = Files.createDirectory(projectRoot.resolve("output"));
        var gate = new PackageGate(true, "mvn package -DskipTests", buildExecutor);
        gate.setFileBasePath(projectRoot.toString());
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(projectRoot.toString())).thenReturn(tempDir.toString());
        var files = new FileService(projectRoot.toString(), new ObjectMapper());
        var props = new BuildToolProbeProperties();
        props.setOutputDirectories(Map.of("maven", List.of("target")));
        gate.setStagedPomRepair(new StagedPomRepair(files, new FileRoleClassifier(props), new ProtectedPaths(files),
                new LegacyMergeObserver(files, new LegacyCandidateObserver(files))));
        return gate;
    }

    @Test
    void packagingClean_declaredPackagingPluginButPlainArchive_returnsBlocker() throws Exception {
        // 2026-07-03 field run 2: the boot plugin was declared WITHOUT an executions block and no
        // parent bound it — the packaging goal never ran, `mvn package` exited 0, and the produced
        // plain jar dies at launch with "no main manifest attribute". The gate must require an
        // entry-point manifest attribute whenever the build config states application intent.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), """
                <project><build><plugins><plugin>
                  <groupId>org.springframework.boot</groupId>
                  <artifactId>spring-boot-maven-plugin</artifactId>
                </plugin></plugins></build></project>
                """);
        writeJar("demo-0.0.1-SNAPSHOT.jar", null);

        Optional<String> blocker = markerGateOverTempDir().verifyPackageable("c");

        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("no entry-point manifest attribute");
        assertThat(blocker.get()).contains("packaging execution never ran");
    }

    @Test
    void packagingClean_launchableArchive_returnsEmpty() throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), """
                <project><build><plugins><plugin>
                  <artifactId>spring-boot-maven-plugin</artifactId>
                </plugin></plugins></build></project>
                """);
        writeJar("demo-0.0.1-SNAPSHOT.jar", "org.example.Launcher");

        assertThat(markerGateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    @Test
    void packagingClean_noApplicationMarkerInBuildConfig_plainArchiveIsFine() throws Exception {
        // Self-gate: a library project produces a plain archive legitimately — no opinion.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        writeJar("lib-1.0.jar", null);

        assertThat(markerGateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    @Test
    void packagingClean_markerButNoArchiveFound_abstains() throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"),
                "<project><build><plugins><plugin><artifactId>spring-boot-maven-plugin</artifactId></plugin></plugins></build></project>");

        assertThat(markerGateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    // ── evasion #4: injection-wiring check (T4-BW, false completion #3) ────────

    private void writeSource(String relativePath, String code) throws Exception {
        java.nio.file.Path file = tempDir.resolve("src/main/java").resolve(relativePath);
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, code);
    }

    @Test
    void packagingClean_butInjectedTypeHasNoBeanSource_returnsBlocker() throws Exception {
        // 2026-07-04 false completion #3 (run 13): the last merged mutation full-rewrote a
        // service dropping its container marker while a controller still injected it — the
        // artifact compiled and packaged but died at context refresh. The gate must prove the
        // wiring statically (execution-free; this is NOT a boot gate).
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        writeSource("web/ItemController.java", """
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class ItemController {
                    @Autowired
                    private ItemService itemService;
                }
                """);
        writeSource("service/ItemService.java", "public class ItemService {}");

        PackageGate gate = gateOverTempDir();

        // T4-CX: the wiring FORECAST moved out of the packaging verdict. Packaging is a fact about
        // the archive just produced; this is a prediction about starting it, and the boot gate
        // measures the same property for real. As the last step of verifyPackageable it blocked
        // closure before anything booted — run 2026-07-27_22-48-26 packaged 4x, was blocked here
        // 4x, ran the boot gate 0 times, and shipped an unverified criterion as its only miss.
        assertThat(gate.verifyPackageable("c")).isEmpty();

        Optional<String> blocker = gate.predictedStartupWiringFailure();
        assertThat(blocker).isPresent();
        assertThat(blocker.get()).contains("cannot start");
        assertThat(blocker.get()).contains("ItemService").contains("ItemController");
        assertThat(blocker.get()).contains("container marker annotation");
    }

    @Test
    void packagingClean_wiringResolves_returnsEmpty() throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        writeSource("web/ItemController.java", """
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class ItemController {
                    @Autowired
                    private ItemService itemService;
                }
                """);
        writeSource("service/ItemService.java", """
                import org.springframework.stereotype.Service;
                @Service
                public class ItemService {}
                """);

        assertThat(gateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    @Test
    void packagingClean_noSourceRoot_wiringCheckAbstains() throws Exception {
        // Best-effort contract: nothing to read = no answer, never a block.
        java.nio.file.Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");

        assertThat(gateOverTempDir().verifyPackageable("c")).isEmpty();
    }

    @Test
    void noResultIsNotFailure_timeoutAndDisabledReturnEmpty() {
        // Packaging observation hardens closure; an environment hiccup must not wedge an
        // otherwise-clean completion. TIMEOUT/SKIPPED → no blocker.
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(any(), any(), any()))
                .thenReturn(new BuildOutcome(BuildResult.TIMEOUT, "", 180000L, "mvn package -DskipTests", "c"));
        assertThat(gate(true).verifyPackageable("c")).isEmpty();

        // Gate disabled → no build invocation at all.
        assertThat(gate(false).verifyPackageable("c")).isEmpty();
        verify(buildExecutor, never()).execute(any(), any(), eq(null));
    }

    // --- T4-DO: the deterministic packaging repair, asked immediately before the build ---

    @TempDir
    Path project;

    /**
     * The claim is not "the pom gets written" but "the build that follows uses it", so the pom is
     * read AT THE MOMENT {@code execute} is called rather than afterwards. Written the other way
     * round this passes even if the repair lands after the build, which is the mistiming that made
     * the boot-gate placement wrong: the self-check packages and then boots, so a repair applied
     * at the boot gate waits a whole 4-cycle interval for a build to consume it.
     */
    @Test
    void theRepairIsAppliedBeforeTheBuildThatConsumesIt() throws Exception {
        unlaunchableJarBesideOneEntryPoint();
        AtomicReference<String> pomSeenByTheBuild = new AtomicReference<>();
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(any())).thenReturn(project.toString());
        when(buildExecutor.execute(any(), any(), any())).thenAnswer(inv -> {
            pomSeenByTheBuild.set(Files.readString(project.resolve("pom.xml")));
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "mvn package -DskipTests", "c");
        });

        gate(true).verifyPackageable("c");

        assertThat(pomSeenByTheBuild.get()).contains("<mainClass>com.example.cli.Main</mainClass>");
    }

    /**
     * The case the repair must DECLINE. A library owes no entry point, and repairing one into it
     * demands a completion model the specification never asked for — T4-DD item 3's own defect.
     */
    @Test
    void aProjectOwingNoEntryPoint_isNotRepairedIntoHavingOne() throws Exception {
        writeCliSource("Library", "public class Library { public int add(int a) { return a; } }");
        unlaunchableJar();
        String pom = minimalPom();
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(any())).thenReturn(project.toString());
        when(buildExecutor.execute(any(), any(), any()))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 900L, "mvn package -DskipTests", "c"));

        gate(true).verifyPackageable("c");

        assertThat(Files.readString(project.resolve("pom.xml"))).isEqualTo(pom);
    }

    private void unlaunchableJarBesideOneEntryPoint() throws Exception {
        writeCliSource("Main", "public class Main { public static void main(String[] args) { } }");
        unlaunchableJar();
        minimalPom();
    }

    private void writeCliSource(String type, String body) throws Exception {
        Path src = project.resolve("src/main/java/com/example/cli/" + type + ".java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.example.cli;\n" + body + "\n");
    }

    /** Written after the sources, as a real build produces it. */
    private void unlaunchableJar() throws Exception {
        Path target = Files.createDirectories(project.resolve("target"));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(
                Files.newOutputStream(target.resolve("app.jar")), manifest)) {
            out.flush();
        }
    }

    private String minimalPom() throws Exception {
        String pom = """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>cli</artifactId>
                    <version>0.0.1-SNAPSHOT</version>
                </project>
                """;
        Files.writeString(project.resolve("pom.xml"), pom);
        return pom;
    }

    /** T1-HD: a packaging build of the merged code that succeeds tells the stuck layer; a failing one does not. */
    @Test
    void aSucceedingPackageBuildIsReportedToTheStuckLayer_aFailingOneIsNot() {
        com.walpro.autobuilder.core.stuck.StuckLayer layer = mock(com.walpro.autobuilder.core.stuck.StuckLayer.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.walpro.autobuilder.core.stuck.StuckLayer> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(layer);
        when(buildExecutor.isEnabled()).thenReturn(true);
        PackageGate g = gate(true);
        org.springframework.test.util.ReflectionTestUtils.setField(g, "stuckLayer", provider);

        when(buildExecutor.execute(any(), any(), any())).thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR,
                "[ERROR] boom", 1L, "mvn package -DskipTests", "cycle-1"));
        g.verifyPackageable("cycle-1");
        org.mockito.Mockito.verify(layer, org.mockito.Mockito.never()).buildSucceeded(any());

        when(buildExecutor.execute(any(), any(), any())).thenReturn(new BuildOutcome(BuildResult.COMPILE_OK,
                "", 1L, "mvn package -DskipTests", "cycle-2"));
        g.verifyPackageable("cycle-2");
        verify(layer).buildSucceeded("cycle-2");
    }
}
