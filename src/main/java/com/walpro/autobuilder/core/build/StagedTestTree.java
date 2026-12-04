package com.walpro.autobuilder.core.build;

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
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
class StagedTestTree {
    private final FileService files;
    private final FileRoleClassifier roles;
    private final LegacyMergeObserver observer;
    private final MergeRollbackService publisher;

    @Autowired(required = false)
    private KernelArtifactPublisher kernelPublisher;

    FileRoleClassifier roles() {
        return roles;
    }

    @FunctionalInterface
    interface Edit {
        void apply(Path tree) throws IOException;
    }

    @FunctionalInterface
    interface Gate {
        /** Returns the actual build outcome when the repair was verified. */
        BuildOutcome verify(Path tree);
    }

    boolean verifyAndPublish(Path live, String cycle, String rule, Edit edit, Gate gate, Edit archive)
            throws IOException {
        var root = files.getRootDir();
        CompileProbeWorkspace.validatePath(root.toString(), root.relativize(live).toString());
        var baseline = CompileProbeWorkspace.inputDigests(live, roles);
        try (var workspace = CompileProbeWorkspace.copy(root, live)) {
            var tree = workspace.directory();
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(tree, roles))) return false;
            workspace.clearBuildOutputs(roles);
            edit.apply(tree);
            var inputs = CompileProbeWorkspace.inputDigests(tree, roles);
            if (inputs.equals(baseline)) return true;

            Map<String, String> writes = new LinkedHashMap<>();
            Map<String, String> originals = new LinkedHashMap<>();
            Set<String> additions = new LinkedHashSet<>();
            Set<String> deletions = new LinkedHashSet<>(baseline.keySet());
            deletions.removeAll(inputs.keySet());
            for (var entry : inputs.entrySet()) {
                var path = entry.getKey();
                if (entry.getValue().equals(baseline.get(path))) continue;
                writes.put(path, Files.readString(tree.resolve(path)));
                if (!baseline.containsKey(path)) additions.add(path);
            }
            var outcome = gate.verify(tree);
            if (outcome == null || Thread.currentThread().isInterrupted()) return false;
            if (!inputs.equals(CompileProbeWorkspace.inputDigests(tree, roles))) return false;
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(live, roles))) return false;
            Set<String> touched = new LinkedHashSet<>(writes.keySet());
            touched.addAll(deletions);
            for (var path : touched) {
                CompileProbeWorkspace.validatePath(live.toString(), path);
                originals.put(path, additions.contains(path) ? "" : Files.readString(live.resolve(path)));
            }
            observer.recordVerifiedTreeRepair(rule, baseline, inputs, writes, deletions, outcome);
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(live, roles))
                    || Thread.currentThread().isInterrupted()) return false;
            archive.apply(live);
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(live, roles))) return false;
            if (kernelPublisher == null) {
                publisher.publishVerified(publisher.snapshot(cycle, originals, additions), live.toString(), files, writes, deletions);
            } else {
                kernelPublisher.publishRepair(live,
                        new KernelArtifactPublisher.VerifiedTree(rule, outcome, baseline, inputs, writes, deletions));
            }
            return true;
        }
    }
}
