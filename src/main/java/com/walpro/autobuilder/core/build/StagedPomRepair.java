package com.walpro.autobuilder.core.build;

import com.walpro.autobuilder.capability.adapter.KernelArtifactPublisher;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.service.FileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.COPY_ATTRIBUTES;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Verifies a standalone POM repair without putting its unverified bytes in the published tree. */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}")
class StagedPomRepair {
    private final FileService files;
    private final FileRoleClassifier roles;
    private final ProtectedPaths protectedPaths;
    private final LegacyMergeObserver observer;

    @Autowired(required = false)
    private KernelArtifactPublisher kernelPublisher;

    record Proposal(Path path, String before, String after) {}

    boolean apply(Path tree, Proposal repair, String cycle, String rule,
                  String packageCommand, Predicate<Path> packageGate) {
        Path project = files.getRootDir();
        try {
            CompileProbeWorkspace.validatePath(project.toString(), project.relativize(tree).toString());
            String path = tree.relativize(repair.path()).toString();
            CompileProbeWorkspace.validatePath(tree.toString(), path);
            if (protectedPaths.refuse(rule, path)) return false;

            var baseline = CompileProbeWorkspace.inputDigests(tree, roles);
            if (!Files.readString(repair.path()).equals(repair.before())) return false;
            Map<String, String> inputs;
            try (var workspace = CompileProbeWorkspace.copy(project, tree)) {
                if (!baseline.equals(CompileProbeWorkspace.inputDigests(workspace.directory(), roles))) return false;
                workspace.clearBuildOutputs(roles);
                Files.writeString(workspace.directory().resolve(path), repair.after());
                inputs = CompileProbeWorkspace.inputDigests(workspace.directory(), roles);
                if (!packageGate.test(workspace.directory()) || Thread.currentThread().isInterrupted()) return false;
                if (!inputs.equals(CompileProbeWorkspace.inputDigests(workspace.directory(), roles))) return false;
            }
            observer.recordVerifiedBuildRepair(cycle, rule, path, repair.before(), repair.after(), baseline,
                    inputs, packageCommand);
            if (!baseline.equals(CompileProbeWorkspace.inputDigests(tree, roles))) return false;
            if (kernelPublisher != null) {
                var build = new BuildOutcome(BuildResult.COMPILE_OK, "", 0, packageCommand, cycle);
                kernelPublisher.publishRepair(tree, new KernelArtifactPublisher.VerifiedTree(rule, build, baseline, inputs,
                        Map.of(path, repair.after()), Set.of()));
                return true;
            }
            return replacePom(repair);
        } catch (IOException | RuntimeException e) {
            log.warn("Staged build repair {} could not be published: {}", rule, e.toString());
            return false;
        }
    }

    private static boolean replacePom(Proposal repair) throws IOException {
        var replacement = Files.createTempFile(repair.path().getParent(), ".autobuilder-pom-", ".tmp");
        try {
            Files.copy(repair.path(), replacement, COPY_ATTRIBUTES, REPLACE_EXISTING);
            Files.writeString(replacement, repair.after());
            if (Thread.currentThread().isInterrupted() || !repair.before().equals(Files.readString(repair.path()))) {
                return false;
            }
            Files.move(replacement, repair.path(), ATOMIC_MOVE, REPLACE_EXISTING);
            return true;
        } finally {
            Files.deleteIfExists(replacement);
        }
    }
}
