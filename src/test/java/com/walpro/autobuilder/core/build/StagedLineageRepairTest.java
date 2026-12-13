package com.walpro.autobuilder.core.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeWorkspace;
import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.BuildExecutor;
import com.walpro.autobuilder.build.FileRoleClassifier;
class StagedLineageRepairTest {
    @TempDir Path project;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void verifiesRelocationBeforePublishingFilesAndGoalReferences(boolean compiles) throws Exception {
        var files = new FileService(project.toString(), new ObjectMapper());
        var output = Files.createDirectory(project.resolve("output"));
        Files.writeString(output.resolve("Old.java"), "class Old {}");
        var repairs = new StructuralTreeRepair.StagedRepairs(
                Map.of("Old.java", Optional.of("class Old {}"), "New.java", Optional.empty()), List.of());
        var structural = mock(StructuralTreeRepair.class);
        var build = mock(BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(structural.repairCandidate(any())).thenAnswer(call -> {
            Path tree = call.getArgument(0, CompileProbeWorkspace.class).directory();
            Files.move(tree.resolve("Old.java"), tree.resolve("New.java"));
            return repairs;
        });
        when(build.executeIn(any(), eq("lineage-resume-repair"), isNull())).thenAnswer(call -> {
            Path tree = Path.of(call.getArgument(0, String.class));
            assertThat(tree.resolve("New.java")).exists();
            assertThat(tree.resolve("Old.java")).doesNotExist();
            assertThat(output.resolve("Old.java")).exists();
            assertThat(output.resolve("New.java")).doesNotExist();
            verify(structural, never()).recordPublishedRelocations(any());
            return new BuildOutcome(compiles ? BuildResult.COMPILE_OK : BuildResult.COMPILE_ERROR, "", 1,
                    "mvn compile", "lineage-resume-repair");
        });
        var observer = new LegacyMergeObserver(files, new LegacyCandidateObserver(files),
                new com.walpro.autobuilder.adapter.LegacyJournalContributors(com.walpro.autobuilder.testsupport.PlannerJournals.kernelFor(files)));
        var repair = new StagedLineageRepair(files, new FileRoleClassifier(new BuildToolProbeProperties()), build, structural,
                observer);
        org.springframework.test.util.ReflectionTestUtils.setField(repair, "kernelPublisher",
                com.walpro.autobuilder.adapter.JournaledPublisherFixture.openOn(files));
        repair.repair();
        if (compiles) {
            assertThat(output.resolve("New.java")).hasContent("class Old {}");
            assertThat(output.resolve("Old.java")).doesNotExist();
            verify(structural).recordPublishedRelocations(repairs);
            try (var reports = Files.list(project.resolve("meta/kernel-shadow"))) {
                assertThat(reports.anyMatch(path -> path.getFileName().toString().startsWith("tree-repair-verified-")))
                        .isTrue();
            }
        } else {
            assertThat(output.resolve("Old.java")).hasContent("class Old {}");
            assertThat(output.resolve("New.java")).doesNotExist();
            verify(structural, never()).recordPublishedRelocations(any());
        }
    }
}
