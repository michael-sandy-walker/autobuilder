package com.walpro.autobuilder;

import com.walpro.autobuilder.testsupport.SourceRoots;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-MR, authority audit row E: the published project tree ({@code output/}) is written only by the fenced publisher
 * ({@code FencedTreePublisher}, through {@code KernelArtifactPublisher}). Every other production class that both writes
 * files and refers to the project tree is listed here with what it writes instead. A new such class fails this test
 * until someone reads it and says where its writes go; a listed class that no longer matches fails it too, so the list
 * stays true.
 *
 * <p>This is a reading aid with a tripwire, not a proof: it matches source text, and a class can reach the tree by a
 * path it builds elsewhere. Each reason below was checked by reading the class at {@code 38512156}
 * (docs/architecture-reconciliation.md, row E).
 */
class PublishedTreeWritersTest {

    private static final Path PACKAGE = Path.of("com/walpro/autobuilder");
    private static final Pattern WRITES = Pattern.compile(
            "Files\\.(write|writeString|delete|deleteIfExists|move|copy)\\("
                    + "|ileService\\.(write[A-Za-z]*|delete[A-Za-z]*|copyFolder|saveUploadedFile)\\(");
    private static final Pattern NAMES_THE_TREE = Pattern.compile(
            "outputPath|resolveOutputPath|\"output\"|outputDir|publishedTree|liveTree");

    /** Where each class's writes go, when it is not the publisher. */
    private static final Map<String, String> NOT_THE_PUBLISHED_TREE = new TreeMap<>(Map.ofEntries(
            Map.entry("adapter/CandidateRecords.java", "candidate records under meta/, by atomic move"),
            Map.entry("adapter/FencedTreePublisher.java", "THE publisher: applies admitted integrations"),
            Map.entry("build/CompileProbeService.java", "a disposable workspace copy (CompileProbeWorkspace)"),
            Map.entry("build/MergeRollbackService.java", "nothing live: publishVerified has no caller (T4-MT)"),
            Map.entry("build/MutationSnapshotService.java", "copies output/ into snapshots/ (reads the tree)"),
            Map.entry("build/ProtectedPaths.java", "baseline copies under its baseline directory"),
            Map.entry("build/RunnableJarGuarantee.java", "repairs on disk only for candidate trees (PackageGate)"),
            Map.entry("build/ValueObservationProbe.java", "a disposable workspace copy"),
            Map.entry("core/bootstrap/BuildSystemBootstrap.java", "seeds output/ only before the project has a journal"),
            Map.entry("core/checkpoint/CheckpointService.java", "checkpoint directories"),
            Map.entry("core/checkpoint/RewindService.java",
                    "a staging copy; with a journal the restore goes through publishRestore (T4-KO); the direct "
                            + "swap runs only without one (T4-MT)"),
            Map.entry("core/coldread/ReverseEngineeringConfirmation.java", "bootstrap/seed.txt and its obligations"),
            Map.entry("core/coldread/ReverseEngineeringJob.java", "the account copy it keeps"),
            Map.entry("core/init/StartModeService.java", "meta/run-start.json"),
            Map.entry("core/init/SystemResetConfig.java",
                    "a reset deletes the whole project state, journal included, and starts a new lineage"),
            Map.entry("core/merge/CapabilityImportService.java", "the cut directory of an import under meta/"),
            Map.entry("core/merge/ProjectInputService.java", "held conflicting files under meta/inputs/"),
            Map.entry("core/merge/ProjectMatchService.java", "its MATCHES report files"),
            Map.entry("core/persistence/RunEndReportService.java", "the run's end report"),
            Map.entry("core/propose/ProposeStep.java", "Autobuilder's own roadmap and proposals (reconciliation Q1)"),
            Map.entry("core/service/ProjectLifecycle.java", "bootstrap/seed.txt"),
            Map.entry("core/service/MutationApplier.java", "the cycle's staged files under mutations/<cycle>/"),
            Map.entry("core/stuck/StuckLayer.java", "the stuck ledger"),
            Map.entry("goal/DerivedTests.java", "spike trees and a disposable copy of the project (T4-MR)"),
            Map.entry("home/HomeController.java", "a project's seed or copy, before any run context opens it"),
            Map.entry("home/ProjectImport.java", "an imported project's copy, before any run context opens it"),
            Map.entry("platform/FileService.java", "the file primitive itself; its callers are listed here"),
            Map.entry("roles/merge/IntegrationCoordinator.java", "the staged merge tree"),
            Map.entry("structure/AdoptionManifest.java", "its manifests under meta/"),
            Map.entry("tools/gena/GENASummarizer.java", "the summary file it is asked to write")));

    @Test
    void onlyThePublisherWritesThePublishedTree() throws IOException {
        var found = new TreeSet<String>();
        try (var files = SourceRoots.mainJavaFiles().stream()) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String text = Files.readString(file);
                if (WRITES.matcher(text).find() && NAMES_THE_TREE.matcher(text).find()) {
                    found.add(PACKAGE.relativize(SourceRoots.relative(file)).toString().replace('\\', '/'));
                }
            }
        }
        var listed = new TreeSet<>(NOT_THE_PUBLISHED_TREE.keySet());
        listed.remove("adapter/FencedTreePublisher.java");  // it may or may not name the tree in these words

        assertThat(found).as("classes that write files and name the project tree; read each new one and list where "
                + "it writes -- the published tree is the fenced publisher's alone").isSubsetOf(NOT_THE_PUBLISHED_TREE.keySet());
        assertThat(listed).as("listed classes that no longer match: take them off the list").isSubsetOf(found);
    }
}
