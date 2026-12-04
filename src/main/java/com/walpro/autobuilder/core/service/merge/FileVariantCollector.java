package com.walpro.autobuilder.core.service.merge;

import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.capability.adapter.LegacyJournalContributors;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.FileRole;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.build.ProtectedPaths;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.model.FileInfo;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.model.SubgoalMetadata;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class FileVariantCollector {

    private final FileService fileService;
    private final MutationSnapshotService mutationSnapshotService;
    private final FileRoleClassifier fileRoleClassifier;

    @Value("#{${autobuilder.kernel.stage-merges:false} or ${autobuilder.kernel.fenced-publication-enabled:false}}")
    private boolean stageMerges;

    @Value("${autobuilder.kernel.require-merge-verdicts:false}")
    private boolean requireJournalVerdicts;

    @Value("${autobuilder.kernel.fenced-publication-enabled:false}")
    private boolean fencedPublication;

    @Autowired(required = false)
    private LegacyJournalContributors journalContributors;

    public boolean selectsJournalCandidates() {
        return requireJournalVerdicts || fencedPublication;
    }

    public boolean usesFencedPublication() {
        return fencedPublication;
    }

    public Map<String, LegacyJournalContributors.Pending> journalCandidates(CycleContextData context) {
        if (!stageMerges || journalContributors == null) return Map.of();
        try {
            var output = fileService.resolveSecurePath(context.outputPath());
            var root = fileService.getRootDir();
            CompileProbeWorkspace.validatePath(root.toString(), root.relativize(output).toString());
            return journalContributors.pending(output);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to read journal candidates: {}", e.toString());
            return Map.of();
        }
    }

    @Autowired(required = false)
    private ProtectedPaths protectedPaths;

    private boolean isBuildConfigFile(String path) {
        return fileRoleClassifier.rolesOf(path).contains(FileRole.BUILD_DESCRIPTOR);
    }

    public List<FileVariant> collect(String relativePath, List<String> alreadyMerged, String activeSubGoalId) throws IOException {
        List<FileVariant> variants = new ArrayList<>();
        List<Path> cycleFolders = fileService.listSubfolders("mutations");

        for (Path cycleFolder : cycleFolders) {
            String cycleId = cycleFolder.getFileName().toString();

            if (alreadyMerged.contains(cycleId)) {
                log.debug("Skipping already merged cycle {}", cycleId);
                continue;
            }

            String candidatePath = "mutations/" + cycleId;
            Path resolvedVariantPath = fileService.resolveSecurePath(candidatePath + "/" + relativePath);
            Path resolvedMetaPath = fileService.resolveSecurePath(candidatePath + "/meta.json");

            if (!fileService.existsResolved(resolvedVariantPath) || !fileService.existsResolved(resolvedMetaPath)) {
                continue;
            }

            CycleContextData ctx;
            try {
                ctx = mutationSnapshotService.readMutationMetaResolved(resolvedMetaPath);
            } catch (IOException e) {
                log.warn("Failed to read meta for cycle {}: {}", cycleId, e.getMessage());
                continue;
            }

            SubgoalMetadata meta = ctx.currentSubGoalId() != null
                    ? SubgoalMetadata.of(ctx.currentSubGoalId(), ctx.currentSubGoalDescription())
                    : SubgoalMetadata.of(null, ctx.currentGoalDescription());

            if (!meta.isValid()) {
                log.debug("Skipping bootstrap or invalid cycle {}", cycleId);
                continue;
            }

            // Build-config files (pom.xml, build.gradle, etc.) are project-wide — skip the
            // subGoalId filter. ACCEPTED variants also bypass it: a mutation that passed LLM +
            // heuristic evaluation is ready to merge regardless of goal-tree restructuring
            // by the planner or analysis agent after evaluation ran (T1-ED).
            boolean subgoalMismatch = activeSubGoalId != null && !activeSubGoalId.isBlank()
                    && !activeSubGoalId.equals(meta.id());
            if (subgoalMismatch && !isBuildConfigFile(relativePath)) {
                if (ctx.mutationState() != MutationAcceptanceState.ACCEPTED) {
                    log.debug("Skipping cycle {} — subgoalId {} does not match active subgoal {}",
                            cycleId, meta.id(), activeSubGoalId);
                    continue;
                }
                log.info("T1-ED: allowing ACCEPTED variant from cycle {} (snapshotSubGoal={}) despite subgoal shift to {}",
                        cycleId, meta.id(), activeSubGoalId);
            }

            if (ctx.merged()) {
                log.debug("Skipping cycle {} marked as merged in meta", cycleId);
                continue;
            }

            if (ctx.mutationState() != MutationAcceptanceState.ACCEPTED) {
                log.debug("Skipping cycle {} — mutationState is {} (not ACCEPTED)", cycleId, ctx.mutationState());
                continue;
            }

            String content = fileService.readStringResolved(resolvedVariantPath);
            Double score = ctx.evaluationOutcome() != null ? ctx.evaluationOutcome().score() : null;
            variants.add(new FileVariant(content, Set.of(meta), cycleId, score));
        }

        return variants;
    }
    
    public Set<String> getAllVariantPaths(CycleContextData context) {
        Set<String> allPaths = new HashSet<>();
        String activeSubGoalId = context.currentSubGoalId();
        try {
            List<Path> cycleFolders = fileService.listSubfolders("mutations");

            for (Path cycleFolder : cycleFolders) {
                String cycleId = cycleFolder.getFileName().toString();

                Path metaPath = fileService.resolveSecurePath("mutations/" + cycleId + "/meta.json");
                if (!fileService.existsResolved(metaPath)) continue;

                CycleContextData ctx = mutationSnapshotService.readMutationMetaResolved(metaPath);
                if (ctx == null || ctx.merged()) continue;
                if (ctx.mutationState() != MutationAcceptanceState.ACCEPTED) continue;

                // Build-config files are project-wide. ACCEPTED variants are also scope-free:
                // a mutation that passed evaluation is ready to merge regardless of goal-tree
                // restructuring (T1-ED). Other files respect the subgoal scope.
                boolean subGoalMatches = activeSubGoalId == null || activeSubGoalId.isBlank()
                        || activeSubGoalId.equals(ctx.currentSubGoalId())
                        || ctx.mutationState() == MutationAcceptanceState.ACCEPTED;

                List<FileInfo> files = fileService.listFiles("mutations/" + cycleId);
                for (FileInfo file : files) {
                    String relative = file.getName().replace('\\', '/');
                    if (relative.equals("meta.json")) continue;
                    if (!subGoalMatches && !isBuildConfigFile(relative)) continue;
                    allPaths.add(relative);
                }
            }
        } catch (IOException e) {
            log.warn("Failed to scan variant paths: {}", e.getMessage());
        }

        return allPaths;
    }

    public boolean hasAnyVariant(CycleContextData context) throws IOException {
        if (selectsJournalCandidates()) return !journalCandidates(context).isEmpty();
        if (stageMerges && !acceptedDeletionOnly(context).isEmpty()) return true;
        Set<String> paths = getAllVariantPaths(context);
        if (paths == null || paths.isEmpty()) {
            return false;
        }

        List<String> alreadyMerged =
                context.mergeTrace() != null
                        ? context.mergeTrace().mergedCycles()
                        : List.of();

        for (String path : paths) {
            List<FileVariant> variants = collect(path, alreadyMerged, context.currentSubGoalId());
            if (variants != null && !variants.isEmpty()) {
                return true; // at least one real candidate exists
            }
        }

        return false;
    }

    /** Captures the accepted legacy batch before setup or per-file synthesis can fail. */
    public Set<String> acceptedCyclesForStaging(List<String> alreadyMerged) throws IOException {
        Set<String> accepted = new LinkedHashSet<>();
        for (var folder : fileService.listSubfolders("mutations")) {
            String cycle = folder.getFileName().toString();
            if (alreadyMerged.contains(cycle)) continue;
            var path = folder.resolve("meta.json");
            if (!fileService.existsResolved(path)) continue;
            try {
                var meta = mutationSnapshotService.readMutationMetaResolved(path);
                if (meta != null && !meta.merged() && meta.mutationState() == MutationAcceptanceState.ACCEPTED) {
                    accepted.add(cycle);
                }
            } catch (IOException e) {
                log.warn("Failed to read meta for cycle {}: {}", cycle, e.getMessage());
            }
        }
        return accepted;
    }

    /** Accepted delete-only proposals have metadata and no file variants for the normal scan. */
    public Set<String> acceptedDeletionOnly(CycleContextData context) throws IOException {
        Set<String> result = new LinkedHashSet<>();
        var merged = context.mergeTrace() == null ? List.<String>of() : context.mergeTrace().mergedCycles();
        for (var folder : fileService.listSubfolders("mutations")) {
            var cycle = folder.getFileName().toString();
            if (merged.contains(cycle)) continue;
            var path = folder.resolve("meta.json");
            if (!fileService.existsResolved(path)) continue;
            var meta = mutationSnapshotService.readMutationMetaResolved(path);
            if (meta == null || meta.merged() || meta.mutationState() != MutationAcceptanceState.ACCEPTED) continue;
            var proposal = meta.evolutionOutcome();
            if (proposal == null || proposal.deletedFiles() == null || proposal.deletedFiles().isEmpty()
                    || proposal.addedOrChangedFiles() != null && !proposal.addedOrChangedFiles().isEmpty()) continue;
            for (var deletion : proposal.deletedFiles()) {
                if (deletion == null || deletion.isBlank() || protectedPaths != null && protectedPaths.isProtected(deletion)) continue;
                var output = fileService.resolveSecurePath(context.outputPath());
                CompileProbeWorkspace.validatePath(output.toString(), deletion);
                if (Files.isRegularFile(output.resolve(deletion))) {
                    result.add(cycle);
                    break;
                }
            }
        }
        return result;
    }
}
