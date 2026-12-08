package com.walpro.autobuilder.core.build;

import com.walpro.autobuilder.port.BuildTool;

import com.walpro.autobuilder.capability.adapter.KernelArtifactPublisher;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.service.FileService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** Checks inherited-tree repairs before exposing them to the first cycle. */
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
public class StagedLineageRepair {
    private final FileService files;
    private final FileRoleClassifier roles;
    private final BuildTool builds;
    private final StructuralTreeRepair structuralRepair;
    private final MergeRollbackService publisher;
    private final LegacyMergeObserver observer;

    @Autowired(required = false)
    private KernelArtifactPublisher kernelPublisher;

    public void repair() throws IOException {
        if (!builds.isEnabled()) return;
        var root = files.getRootDir();
        var live = files.resolveSecurePath("output");
        CompileProbeWorkspace.validatePath(root.toString(), "output");
        var baseline = CompileProbeWorkspace.inputDigests(live, roles);
        try (var workspace = CompileProbeWorkspace.copy(root, live)) {
            var tree = workspace.directory();
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(tree, roles))) return;
            var repairs = structuralRepair.repairCandidate(workspace);
            if (repairs.original().isEmpty()) return;
            workspace.clearBuildOutputs(roles);
            var inputs = CompileProbeWorkspace.inputDigests(tree, roles);
            Map<String, String> originals = new LinkedHashMap<>();
            Map<String, String> writes = new LinkedHashMap<>();
            var newPaths = new LinkedHashSet<String>();
            var deletions = new LinkedHashSet<String>();
            for (var entry : repairs.original().entrySet()) {
                var path = entry.getKey();
                CompileProbeWorkspace.validatePath(tree.toString(), path);
                originals.put(path, entry.getValue().orElse(""));
                if (entry.getValue().isEmpty()) newPaths.add(path);
                if (inputs.containsKey(path)) writes.put(path, Files.readString(tree.resolve(path)));
                else deletions.add(path);
            }
            var build = builds.executeIn(tree.toString(), "lineage-resume-repair", null);
            if (build.result() != BuildResult.COMPILE_OK || Thread.currentThread().isInterrupted()) return;
            if (!inputs.equals(CompileProbeWorkspace.inputDigests(tree, roles))) return;
            observer.recordVerifiedTreeRepair("lineage-resume", baseline, inputs, writes, deletions, build);
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(live, roles))) return;
            for (var path : originals.keySet()) CompileProbeWorkspace.validatePath(live.toString(), path);
            if (kernelPublisher == null) {
                publisher.publishVerified(publisher.snapshot("lineage-resume-repair", originals, newPaths),
                        live.toString(), files, writes, deletions);
            } else {
                kernelPublisher.publishRepair(live,
                        new KernelArtifactPublisher.VerifiedTree("lineage-resume", build, baseline, inputs, writes, deletions));
            }
            structuralRepair.recordPublishedRelocations(repairs);
        }
    }
}
