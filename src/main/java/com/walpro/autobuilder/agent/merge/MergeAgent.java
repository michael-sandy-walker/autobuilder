package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.capability.adapter.KernelArtifactPublisher;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.capability.adapter.LegacyJournalContributors;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import com.walpro.autobuilder.core.build.BuildErrorClassifierAgent;
import com.walpro.autobuilder.core.build.BuildExecutor;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.BuildStderrLines;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.build.FileRole;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.ProtectedPaths;
import com.walpro.autobuilder.core.build.StructuralTreeRepair;
import com.walpro.autobuilder.core.build.TestRunGate;
import com.walpro.autobuilder.core.build.UnrequestedTestSourcePolicy;
import com.walpro.autobuilder.core.engine.ExecutionAgent;
import com.walpro.autobuilder.core.lifecycle.BasicSignals;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.lifecycle.CycleResultState;
import com.walpro.autobuilder.core.lifecycle.SignalType;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.merge.PackageFragmentationReport;
import com.walpro.autobuilder.core.merge.RolledBackReport;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.model.FileInfo;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class MergeAgent implements ExecutionAgent {

    /**
     * T1-HD: a successful build of the merged code is reported to the stuck layer, so a build failure it counted from
     * rejected candidates goes back to watching. A provider, as in {@code TestRunGate}: the stuck layer reaches the
     * build gates, so it cannot be injected directly.
     */
    @Autowired(required = false)
    private ObjectProvider<StuckLayer> stuckLayer;

    private void reportBuildSucceeded(String cycleId) {
        if (stuckLayer == null) return;
        var layer = stuckLayer.getIfAvailable();
        if (layer != null) layer.buildSucceeded(cycleId);
    }


    private final FileService fileService;
    private final FileVariantCollector fileVariantCollector;
    private final MergeProcessor mergeProcessor;

    /** T4-CQ: operator-declared paths no writer may touch; optional in narrow tests. */
    @Autowired(required = false)
    private ProtectedPaths protectedPaths;
    private final CycleMergeTracker cycleMergeTracker;
    private final MergeActionRegistrar mergeActionRegistrar;
    private final GoalPlannerService goalPlannerService;
    private final BuildExecutor buildExecutor;
    private final BlockerSubgoalInjector blockerSubgoalInjector;

    private final MergeRollbackService mergeRollbackService;
    private final MutationSnapshotService mutationSnapshotService;
    private final CompileProbeService compileProbeService;
    private final BuildErrorClassifierAgent buildErrorClassifierAgent;
    private final PackageFragmentationCheck packageFragmentationCheck;
    private final FileRoleClassifier fileRoleClassifier;

    /** T5-H: optional behaviour trace logger. */
    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /**
     * T4-DR: the one home for tree-property repairs, shared with the start-of-run pass. Optional
     * so existing constructions keep working; when absent the repairs simply do not run.
     *
     * <p>This replaced a direct {@code WiringFactsAnalyzer} field. The analyzer is now the
     * repair's own collaborator, because the merge is no longer the only caller.
     */
    @Setter
    @Autowired(required = false)
    private StructuralTreeRepair structuralTreeRepair;

    /** T6-T: the test gate, told when a candidate's run becomes the tree's; optional in unit tests. */
    @Setter
    @Autowired(required = false)
    private TestRunGate testRunGate;

    @Autowired(required = false)
    private LegacyMergeObserver kernelMergeObserver;

    @Autowired(required = false)
    private KernelArtifactPublisher kernelPublisher;

    private static final String AGENT_ID = "StaticMergeAgent";

    @Override
    public CycleContextData execute(CycleContextData context) {
        log.info("Executing agent (role={})", role());

        try {
            return mergeCompletedBranch(context);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public CycleContextData mergeCompletedBranch(CycleContextData context) throws IOException {
        // T1-BP: defensive guard — eligibility explainer already blocks this path, but guard here
        // as a safety net in case MergeAgent is invoked directly (e.g. tests or future call sites).
        if (context.currentSubGoalId() == null || context.currentSubGoalId().isBlank()) {
            log.warn("MergeAgent: no active subgoal (currentSubGoalId=null/blank) — skipping merge.");
            return context;
        }

        String cycleId = context.cycleName();
        boolean journalDriven = fileVariantCollector.selectsJournalCandidates();
        if (!journalDriven && cycleMergeTracker.isAlreadyMerged(cycleId)) {
            log.debug("Skipping merge — cycle {} already marked as merged", cycleId);
            return context;
        }
        // T4-MH: a merge is staged in a copy of the tree and recorded before it is published; there is no route that
        // writes the live tree directly. Without the observer that records it, nothing is merged.
        if (kernelMergeObserver == null) {
            log.warn("A merge is staged and recorded before publication, and no merge observer is configured; skipping merge");
            return context.withMerged(false).revokeWindow("merge");
        }

        var journalSelection = journalDriven ? fileVariantCollector.journalCandidates(context) : null;
        var staged = new StagedMergeAttempt();
        Set<String> legacySelection = Set.of();
        String evaluatedMutation = context.evolutionRanThisCycle() ? "mutations/" + cycleId : context.mutationPath();
        boolean evaluatedMutationRetired = false;
        CycleContextData result;
        String unpublished = "merge ended without publishing it";
        try {
            List<String> alreadyMergedCycles = journalSelection == null ? cycleMergeTracker.getMergedCycles(context) : List.of();
            Set<String> allPaths;
            Set<String> deletionOnly;
            if (journalSelection == null) {
                legacySelection = fileVariantCollector.acceptedCyclesForStaging(alreadyMergedCycles);
                allPaths = fileVariantCollector.getAllVariantPaths(context);
                deletionOnly = fileVariantCollector.acceptedDeletionOnly(context);
                if (reprobeDeferredMutations(context, allPaths, alreadyMergedCycles, deletionOnly)) {
                    allPaths = fileVariantCollector.getAllVariantPaths(context);
                    deletionOnly = fileVariantCollector.acceptedDeletionOnly(context);
                }
            } else {
                allPaths = new TreeSet<>();
                deletionOnly = new LinkedHashSet<>();
                for (var entry : journalSelection.entrySet()) {
                    var proposal = entry.getValue();
                    allPaths.addAll(proposal.writes().keySet());
                    if (proposal.writes().isEmpty()) deletionOnly.add(entry.getKey());
                }
            }

            staged.workspace = compileProbeService.openWorkspace(context);
            result = merge(context, alreadyMergedCycles, allPaths, deletionOnly, staged, journalSelection);
        } catch (IOException | RuntimeException e) {
            if (e instanceof InterruptedIOException || Thread.currentThread().isInterrupted()) {
                unpublished = null;
                throw e;
            }
            unpublished = e.toString();
            if (staged.publicationStarted) throw e;
            log.warn("Discarding staged merge {} before publication", cycleId, e);
            result = context.withMerged(false).revokeWindow("merge");
        } finally {
            closeWorkspace(staged.repairWorkspace, cycleId);
            closeWorkspace(staged.workspace, cycleId);
            // Bounds retries: a candidate this merge left accepted counts an attempt; published or rejected ones do not.
            if (unpublished != null && !Thread.currentThread().isInterrupted()) {
                if (journalSelection != null) {
                    kernelMergeObserver.deferJournalCandidates(cycleId,
                            selectedMutations(journalSelection.keySet(), journalSelection), unpublished);
                } else {
                    for (String selected : legacySelection) {
                        if (!staged.publishedCycles.contains(selected) && mutationSnapshotService.deferStagedMerge(selected)
                                && ("mutations/" + selected).equals(evaluatedMutation)) {
                            evaluatedMutationRetired = true;
                        }
                    }
                }
            }
        }
        if (evaluatedMutationRetired && result.mutationState() == MutationAcceptanceState.ACCEPTED) {
            return result.withMutationState(MutationAcceptanceState.REJECTED);
        }
        return result;
    }

    private static final class StagedMergeAttempt {
        private CompileProbeWorkspace workspace;
        private CompileProbeWorkspace repairWorkspace;
        private boolean publicationStarted;
        private Set<String> publishedCycles = Set.of();
    }

    private void closeWorkspace(CompileProbeWorkspace workspace, String cycleId) {
        if (workspace == null) return;
        try {
            workspace.close();
        } catch (IOException e) {
            log.warn("Could not clean merge workspace for {}: {}", cycleId, e.toString());
        }
    }

    private CycleContextData merge(CycleContextData context, List<String> alreadyMergedCycles, Set<String> allPaths,
                                   Set<String> deletionOnly, StagedMergeAttempt staged,
                                   Map<String, LegacyJournalContributors.Pending> journalSelection) throws IOException {
        var workspace = staged.workspace;
        String outputPath = context.outputPath();
        String mergeTree = workspace.directory().toString();
        String cycleId = context.cycleName();
        var baselineInputs = CompileProbeWorkspace.inputDigests(workspace.directory(), fileRoleClassifier);
        Map<String, Map<String, String>> contributingVariants = new LinkedHashMap<>();
        Map<String, Set<String>> contributingDeletions = new LinkedHashMap<>();
        Map<String, MergeResult> stagedResults = new LinkedHashMap<>();
        Map<String, String> stagedWrites = new LinkedHashMap<>();
        List<String> successfullyMergedPaths = new ArrayList<>();
        // T1-DW: pre-merge originals for rollback; populated as each file is about to be written.
        Map<String, String> originalContents = new LinkedHashMap<>();
        Set<String> newlyAddedPaths = new LinkedHashSet<>();
        // T1-EG: union of every mutation cycle whose variant fed a successful merge this cycle.
        // Used in the rollback branch to mark each contributing cycle's meta.json as REJECTED so
        // FileVariantCollector does not re-pick it on subsequent cycles.
        Set<String> contributingCyclesAccumulated = new LinkedHashSet<>();
        // T4-BA: package-fragmentation conflicts found by the interim guard this cycle. Threaded
        // into PackageFragmentationReport after the loop so the next evolution prompt sees them.
        List<PackageFragmentationReport.Conflict> fragmentationConflicts = new ArrayList<>();

        for (String path : allPaths) {
            if (protectedPaths != null && protectedPaths.refuse("the merge", path)) {
                continue;
            }
            if (isUnrequestedTestSource(path, context)) {
                log.info("T2-EW: not merging unrequested test source {} — the goal specification asks"
                        + " for no tests, so this file can satisfy no gate and can break packaging", path);
                continue;
            }
            List<FileVariant> variants = journalSelection == null
                    ? fileVariantCollector.collect(path, alreadyMergedCycles, context.currentSubGoalId())
                    : journalSelection.entrySet().stream().filter(entry -> entry.getValue().writes().containsKey(path))
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> new FileVariant(entry.getValue().writes().get(path), Set.of(entry.getValue().goal()),
                            entry.getKey(), null)).toList();

            if (variants.isEmpty()) {
                log.debug("No variants found for {}", path);
                continue;
            }

            CompileProbeWorkspace.validatePath(mergeTree, path);
            String outputFileRel = mergeTree + "/" + path;

            boolean fileExistsInOutput = fileService.exists(outputFileRel);

            // T4-BH: defence-in-depth package-fragmentation guard. The probe-time gate at
            // CompileProbeService is the canonical write-time check; this merge-time call
            // catches paths that bypass the probe (probe disabled, future writers). Uses the
            // shared PackageFragmentationCheck — same invariant, single home. The broken
            // T4-BA `!fileExistsInOutput` ordering was removed: it never fired in production
            // because the probe leaves files on disk before MergeAgent runs.
            // T1-HL / T4-MH: the check reads the change set, not the path alone -- a contributor that writes
            // the type here and deletes it where it was is moving it, and the tree it describes holds it once.
            Set<String> variantOrigins = new LinkedHashSet<>();
            for (FileVariant v : variants) variantOrigins.add(v.originCycleId());
            Optional<PackageFragmentationCheck.Conflict> conflict = packageFragmentationCheck.check(Map.of(path, ""),
                    mergeTree, deletionsAsked(variantOrigins, journalSelection).keySet());
            if (conflict.isPresent()) {
                PackageFragmentationCheck.Conflict c = conflict.get();
                log.warn("T4-BH: package fragmentation — type {} already exists at {}; "
                                + "rejecting fragmenting file {}",
                        c.simpleName(), c.existingPath(), c.candidatePath());
                fragmentationConflicts.add(
                        new PackageFragmentationReport.Conflict(c.simpleName(), c.existingPath(), c.candidatePath()));
                // Mark every contributing mutation REJECTED in its meta.json — without this
                // the ACCEPTED variant stays on disk and FileVariantCollector re-picks it
                // every cycle, producing a silent no-op re-skip loop instead of progress.
                for (FileVariant v : variants) {
                    if (v.originCycleId() != null && !v.originCycleId().isBlank()) {
                        mutationSnapshotService.markMutationRejected(v.originCycleId());
                    }
                }
                if (behaviourLogger != null) {
                    behaviourLogger.packageFragmentationDetected(cycleId, c.simpleName(),
                            c.existingPath(), c.candidatePath());
                }
                continue;
            }

            String baseContent = fileExistsInOutput ? fileService.readString(outputFileRel) : "";

            MergeResult result = mergeProcessor.synthesize(path, baseContent, variants, fileExistsInOutput, context);
            if (!result.wasSuccessful()) throw new IOException("Could not synthesize merge for " + path);

            // T1-DW: the original is kept so the publication can be checked against it and the staged copy discarded.
            originalContents.put(path, baseContent);
            if (!fileExistsInOutput) {
                newlyAddedPaths.add(path);
            }
            String content = protectedPaths != null
                    ? protectedPaths.preserve("the merge", path, result.currentContent()) : result.currentContent();
            fileService.writeFileResolved(fileService.resolveSecurePath(outputFileRel), content);
            stagedWrites.put(path, content);
            stagedResults.put(path, result);

            successfullyMergedPaths.add(path);
            if (result.contributingCycles() != null) {
                contributingCyclesAccumulated.addAll(result.contributingCycles());
                for (var variant : variants) {
                    if (result.contributingCycles().contains(variant.originCycleId())) {
                        contributingVariants.computeIfAbsent(variant.originCycleId(), ignored -> new LinkedHashMap<>())
                                .put(path, variant.content());
                    }
                }
            }
        }

        // A delete directive is part of the mutation. The merge loop above walks the mutation
        // directories, which hold only what was written, so a deletion has no variant to merge
        // and until 2026-09-14 was never applied: the file the model asked to remove stayed in
        // the tree, and the loop then judged the tree for the defect the deletion had cleared.
        // The originals go into the rollback point like any overwritten file.
        contributingCyclesAccumulated.addAll(deletionOnly);
        Set<String> deletedInMerge = applyDeletions(contributingCyclesAccumulated, mergeTree, originalContents,
                contributingDeletions, journalSelection);
        contributingCyclesAccumulated.retainAll(contributingVariants.keySet());
        contributingCyclesAccumulated.addAll(contributingDeletions.keySet());

        // T4-BA: if the guard rejected any fragmenting file this cycle, carry the conflicts
        // forward exactly one cycle (single-cycle TTL via ContextLineageTracker) so the next
        // evolution prompt tells the LLM to consolidate the type rather than re-split it.
        // Both return paths below derive from `context`, so setting it here is sufficient.
        // The same observation is registered in the orchestration graph so the meta-deliberation
        // and analysis agents see recurring fragmentation without scraping the behaviour log.
        if (!fragmentationConflicts.isEmpty()) {
            PackageFragmentationReport fragmentationObservation =
                    new PackageFragmentationReport(cycleId, List.copyOf(fragmentationConflicts));
            context = context
                    .withPackageFragmentationThisCycle(true)
                    .withPackageFragmentation(fragmentationObservation);
            mergeActionRegistrar.registerPackageFragmentationRejection(AGENT_ID, context, fragmentationObservation);
        }

        // T1-DW: snapshot pre-merge state; used in the build gate below.
        MergeRollbackPoint rollbackPoint = originalContents.isEmpty() ? null
                : mergeRollbackService.snapshot(cycleId, originalContents, newlyAddedPaths);

        // T1-CD: FileVariantCollector.collect() now filters to ACCEPTED-only variants. When no
        // ACCEPTED variants exist (all already merged, or the acceptance happened in a cycle that
        // is no longer on disk), the loop above is a no-op and mergeActionRegistrar is never
        // called. Without a graph record, isAcceptedNotMergedAttempt() stays permanently true,
        // blocking evolution forever. Register a SKIPPED action so the snapshot's lastMerge
        // becomes non-null and the stale "accepted-not-merged" state is cleared.
        if (successfullyMergedPaths.isEmpty() && deletedInMerge.isEmpty()) {
            log.debug("No ACCEPTED variants found to merge — registering SKIPPED merge action to clear graph state");
            mergeActionRegistrar.registerMerge(AGENT_ID, context, null);
        }

        // Compute file count of this mutation for T2-AJ complexity-adaptive tolerance.
        EvolutionOutcome evolutionOutcome = context.evolutionOutcome();
        int mergedFileCount = 0;
        if (evolutionOutcome != null) {
            mergedFileCount += (evolutionOutcome.addedOrChangedFiles() != null ? evolutionOutcome.addedOrChangedFiles().size() : 0);
            mergedFileCount += (evolutionOutcome.deletedFiles() != null ? evolutionOutcome.deletedFiles().size() : 0);
        }

        // T1-DY: persistent merge-state mutations (incrementGoalMergeCount, recordMergedFiles,
        // mutationMerged behaviour event) USED to fire here, BEFORE the post-merge build runs.
        // Now they are deferred to commitMergeState() which is called only when the build gate
        // confirms the merge persists on disk (not rolled back). Keeps mergeCount = 0 for
        // rolled-back cycles so T3-BL's criteria-banked early-exit doesn't fire on phantom merges.

        // T1-DX: track whether this cycle was rolled back so the trailer skips
        // markCyclesAsMerged + clears state instead of reporting phantom progress.
        boolean rolledBackThisCycle = false;
        LegacyMergeObserver.Staged kernelStaged = null;
        LegacyMergeObserver.Repaired kernelRepaired = null;
        boolean hasStagedEdits = !successfullyMergedPaths.isEmpty() || !deletedInMerge.isEmpty();
        kernelStaged = kernelMergeObserver.staged(context.withOutputPath(mergeTree), originalContents, newlyAddedPaths,
                successfullyMergedPaths, deletedInMerge, contributingCyclesAccumulated, true).orElse(null);
        BuildOutcome observedMergeBuild = null;

        // T4-AN-1: post-merge compile gate. Only invoke when something was actually written —
        // running the build on a SKIPPED merge would just re-validate the prior state.
        if (hasStagedEdits) {
            if (kernelStaged == null) throw new IOException("Could not record staged merge for " + cycleId);
            workspace.clearBuildOutputs(fileRoleClassifier);
            Map<String, String> gateInputs = CompileProbeWorkspace.inputDigests(workspace.directory(), fileRoleClassifier);
            var recorded = kernelMergeObserver.recordManifest(kernelStaged, baselineInputs, gateInputs,
                    contributingVariants, contributingDeletions);
            if (journalSelection != null && !recorded.fullyMatched()) {
                log.info("Leaving staged merge {} pending without matching journal verdicts", cycleId);
                return context.withMerged(false).revokeWindow("merge");
            }
            LegacyMergeObserver.Manifest stagedManifest = recorded.manifest();
            // T1-DW: capture previous outcome BEFORE overwriting — rollback condition needs it.
            BuildOutcome previousBuildOutcome = context.buildOutcome();
            BuildOutcome buildOutcome = buildExecutor.executeIn(mergeTree, cycleId, null);
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Merge interrupted during staged build");
            }
            log.info("MergeAgent T4-AN-1: post-merge build result={} ({} paths merged)",
                    buildOutcome.result(), successfullyMergedPaths.size());
            if (buildOutcome.result() == BuildResult.COMPILE_OK) {
                verifyInputs(workspace.directory(), gateInputs, "Candidate input changed during staged build");
            }

            StructuralTreeRepair.StagedRepairs repairs = null;
            if (structuralTreeRepair != null && buildOutcome.result() == BuildResult.COMPILE_OK) {
                verifyStagedChanges(rollbackPoint, outputPath, mergeTree, stagedWrites, deletedInMerge);
                var verifiedRepair = verifyRepair(staged, context.withOutputPath(mergeTree), kernelStaged, gateInputs);
                if (verifiedRepair != null) {
                    repairs = verifiedRepair.repairs();
                    mergeTree = staged.repairWorkspace.directory().toString();
                    includeRepairs(mergeTree, repairs, originalContents, newlyAddedPaths, stagedWrites, deletedInMerge);
                    rollbackPoint = mergeRollbackService.snapshot(cycleId, originalContents, newlyAddedPaths);
                    kernelRepaired = verifiedRepair.recorded();
                    gateInputs = verifiedRepair.inputs();
                    buildOutcome = verifiedRepair.build();
                }
            }
            observedMergeBuild = buildOutcome;
            // T5-N: attempt-level build trace for the post-merge gate.
            if (behaviourLogger != null) {
                String errorKind = null;
                if (buildOutcome.result() == BuildResult.COMPILE_ERROR) {
                    BuildErrorClassifier.Classification c = BuildErrorClassifier.classify(buildOutcome.stderrTail());
                    errorKind = c != null && c.kind() != null ? c.kind().name() : null;
                }
                behaviourLogger.buildFixAttempt(context.cycleName(), "post-merge", 0, null,
                        errorKind, null, List.of(), buildOutcome.result().name(),
                        buildOutcome.durationMs());
            }
            context = context.withBuildOutcome(buildOutcome);

            if (buildOutcome.result() != BuildResult.COMPILE_OK && buildOutcome.result() != BuildResult.COMPILE_ERROR) {
                log.info("Leaving staged merge {} eligible for retry after build {}", cycleId, buildOutcome.result());
                if (kernelStaged != null) kernelMergeObserver.completed(context, kernelStaged, kernelRepaired, buildOutcome, true);
                return context.withBuildOutcome(previousBuildOutcome).withMerged(false).revokeWindow("merge");
            }

            if (buildOutcome.result() == BuildResult.COMPILE_ERROR) {
                // The staged copy is discarded and the live tree was never touched. A build that was already broken,
                // or a change to the build descriptor, also asks for a build fix (T1-DQ / T1-DV).
                boolean prevWasOk = previousBuildOutcome == null
                        || previousBuildOutcome.result() == BuildResult.COMPILE_OK;
                var attemptedPaths = List.copyOf(originalContents.keySet());
                boolean buildConfigMutation = touchesBuildConfig(attemptedPaths);
                log.info("Discarding staged merge {} after build {}", cycleId, buildOutcome.result());
                // Restore pre-merge build outcome so the next cycle doesn't see a stale COMPILE_ERROR.
                context = context.withBuildOutcome(previousBuildOutcome);

                // T1-EG: mark every contributing mutation's meta.json as REJECTED. Without
                // this, the deferred ACCEPTED variant stays on disk and FileVariantCollector
                // re-picks it next cycle — producing the same merge → build-fail → rollback
                // loop indefinitely.
                if (journalSelection != null) {
                    kernelMergeObserver.rejectJournalCandidates(cycleId,
                            selectedMutations(contributingCyclesAccumulated, journalSelection));
                } else {
                    for (String contributing : contributingCyclesAccumulated) {
                        mutationSnapshotService.markMutationRejected(contributing);
                    }
                }

                // T1-DX / T4-AN-4: classify and capture a forward-signal observation so the next cycle's
                // planner / evolution prompts see what was rolled back and why. Uses the adaptive
                // classifier when enabled, otherwise falls through to the T2-CT pattern matcher.
                var diagnostics = buildOutcome;
                if (buildOutcome.stderrTail() != null) {
                    diagnostics = new BuildOutcome(buildOutcome.result(),
                            buildOutcome.stderrTail().replace(mergeTree + "/", ""),
                            buildOutcome.durationMs(), buildOutcome.command(), buildOutcome.cycleId());
                }
                BuildErrorClassifier.Classification classification =
                        buildErrorClassifierAgent.classify(diagnostics.stderrTail());
                // T4-BD: prefer the classifier's structured summary line; fall back to the
                // shared single-line picker when the pattern fallback didn't populate it.
                String stderrSummary = classification.summaryLine() != null
                        ? classification.summaryLine()
                        : BuildStderrLines.pickBestSingleLine(diagnostics.stderrTail());
                RolledBackReport observation = new RolledBackReport(
                        cycleId,
                        List.copyOf(attemptedPaths),
                        stderrSummary,
                        classification.kind()
                );
                context = context.withLastRollback(observation);
                rolledBackThisCycle = true;

                if (behaviourLogger != null) {
                    behaviourLogger.mergeRolledBack(cycleId, successfullyMergedPaths,
                            stderrSummary, classification.kind().name());
                }

                // T5-X: persist the rollback to the orchestration graph so OrchestrationSnapshotService —
                // the meta-deliberation agent's context source — can see it. Without this, the per-path
                // merge/MERGED actions registered earlier in the loop are the only graph observation and
                // describe a state the build gate immediately reverted.
                mergeActionRegistrar.registerMergeRollback(AGENT_ID, context, observation);
                if (!prevWasOk || buildConfigMutation) {
                    // Keep the live outcome and give the next repair cycle the staged compiler's diagnostics.
                    context = requestBuildFix(context, diagnostics, attemptedPaths, buildConfigMutation);
                }
            } else if (buildOutcome.result() == BuildResult.COMPILE_OK) {
                verifyInputs(fileService.resolveSecurePath(outputPath), baselineInputs,
                        "Published inputs changed while staging merge");
                if (journalSelection != null && kernelPublisher == null
                        && !kernelMergeObserver.recordJournalVerdicts(kernelStaged, stagedManifest)) {
                    log.info("Leaving staged merge {} pending after journal verdicts changed", cycleId);
                    return context.withMerged(false).revokeWindow("merge");
                }
                verifyInputs(Path.of(mergeTree), gateInputs, "Candidate inputs changed before publication");
                verifyStagedChanges(rollbackPoint, outputPath, mergeTree, stagedWrites, deletedInMerge);
                kernelMergeObserver.recordVerifiedInputs(kernelStaged, gateInputs, buildOutcome);
                var verifiedTree = new KernelArtifactPublisher.VerifiedTree("merge", buildOutcome, baselineInputs,
                        gateInputs, stagedWrites, deletedInMerge);
                publishStaged(staged, outputPath, rollbackPoint, verifiedTree, kernelStaged, stagedManifest);
                staged.publishedCycles = Set.copyOf(contributingCyclesAccumulated);
                if (kernelPublisher == null) {
                    kernelMergeObserver.recordPublication(outputPath, kernelStaged, kernelRepaired, baselineInputs, gateInputs);
                }
                if (repairs != null) structuralTreeRepair.recordPublishedRelocations(repairs);
                for (var entry : stagedResults.entrySet()) {
                    mergeProcessor.recordMerge(entry.getKey(), cycleId, entry.getValue());
                    context = cycleMergeTracker.track(context, entry.getKey(), entry.getValue());
                    mergeActionRegistrar.registerMerge(AGENT_ID, context, entry.getValue());
                }
                if (stagedResults.isEmpty()) {
                    mergeActionRegistrar.registerMerge(AGENT_ID, context,
                            MergeResult.asMerged(null, null, Set.copyOf(contributingCyclesAccumulated)));
                }
                mergedFileCount = stagedWrites.size() + deletedInMerge.size();
                reportBuildSucceeded(cycleId);
                // T1-DR: build is fixed — clean up any stale BUILD_FIX subgoals
                blockerSubgoalInjector.clearActiveBuildFixSubgoals();

                // T2-EQ (revised 2026-07-27, user call): packaging is NOT verified here. A merge
                // mid-run leaves a partial skeleton, and "the classes compile" is the right bar
                // for one — "the whole project packages" is an end-stage property. Demanding it
                // per merge hijacked the loop into build plumbing on its first merge. The check
                // now lives at the halt edge (`PreHaltPackagingCheck`), where the run is claiming
                // to be finished. This branch keeps only the compile-blocker cleanup above.
                // T1-DU/T4-BZ-2: no stored BUILD_BROKEN to clear — DerivedFacts.buildBroken
                // reads the buildOutcome this branch just observed as COMPILE_OK.
            }
        }

        if (kernelStaged != null) {
            kernelMergeObserver.completed(context, kernelStaged, kernelRepaired, observedMergeBuild, rolledBackThisCycle);
        }

        // T1-DX: on the rollback path, skip markCyclesAsMerged (the cycle did NOT merge)
        // and clear cycle-level state that downstream closure helpers in CycleExecutor would
        // otherwise read as phantom progress (mutationState=ACCEPTED, merged=true, score>=0.75).
        if (rolledBackThisCycle) {
            return context
                    .withRolledBackThisCycle(true)
                    .withMerged(false)
                    .withMutationState(null)
                    .withCycleResultState(CycleResultState.ROLLED_BACK)
                    .withLastAcceptedMutationFileCount(0)
                    .revokeWindow("merge");
        }

        // T1-DY: commit persistent merge-state mutations only when the cycle actually persisted
        // a merge — i.e. something was written AND rollback did not undo it. Build-disabled mode
        // satisfies this trivially (rolledBackThisCycle stays false). The SKIPPED-merge branch
        // (successfullyMergedPaths empty) does not commit because there is nothing to commit.
        if (!successfullyMergedPaths.isEmpty() || !deletedInMerge.isEmpty()) {
            commitMergeState(context, List.copyOf(stagedWrites.keySet()), mergedFileCount);
        }

        // Consume merge role signal so it doesn't keep firing.
        if (!hasStagedEdits) {
            return context.withMerged(false).revokeWindow("merge");
        }
        return cycleMergeTracker.markCyclesAsMerged(context, contributingCyclesAccumulated)
                .withLastAcceptedMutationFileCount(mergedFileCount)
                .revokeWindow("merge");
    }

    private static Set<MutationId> selectedMutations(
            Set<String> cycles, Map<String, LegacyJournalContributors.Pending> selection) {
        return cycles.stream().map(selection::get).filter(Objects::nonNull)
                .map(LegacyJournalContributors.Pending::mutation).collect(Collectors.toSet());
    }

    private record VerifiedRepair(StructuralTreeRepair.StagedRepairs repairs, LegacyMergeObserver.Repaired recorded,
                                  Map<String, String> inputs, BuildOutcome build) {}

    private VerifiedRepair verifyRepair(StagedMergeAttempt staged, CycleContextData synthesis,
                                        LegacyMergeObserver.Staged observation, Map<String, String> synthesisInputs)
            throws IOException {
        String cycleId = synthesis.cycleName();
        try {
            // A failed repair or repair build can damage its copy without invalidating the verified synthesis.
            var workspace = compileProbeService.openWorkspace(synthesis);
            staged.repairWorkspace = workspace;
            verifyInputs(workspace.directory(), synthesisInputs, "Repair copy differs from synthesis");
            var repairs = structuralTreeRepair.repairCandidate(workspace);
            if (repairs.original().isEmpty()) return null;

            workspace.clearBuildOutputs(fileRoleClassifier);
            var inputs = CompileProbeWorkspace.inputDigests(workspace.directory(), fileRoleClassifier);
            var changedPaths = new TreeSet<>(synthesisInputs.keySet());
            changedPaths.addAll(inputs.keySet());
            changedPaths.removeIf(path -> Objects.equals(synthesisInputs.get(path), inputs.get(path)));
            if (!repairs.original().keySet().containsAll(changedPaths)) {
                throw new IOException("Repair changed inputs outside its recorded paths");
            }
            var build = buildExecutor.executeIn(workspace.directory().toString(), cycleId + "-merge-repair", null);
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Merge interrupted during repair build");
            }
            log.info("MergeAgent: staged repair build result={} ({} paths repaired)", build.result(), repairs.original().size());
            if (build.result() != BuildResult.COMPILE_OK) return null;

            verifyInputs(workspace.directory(), inputs, "Candidate input changed during staged repair build");
            var recorded = kernelMergeObserver.repaired(synthesis.withOutputPath(workspace.directory().toString()),
                    observation, repairs.original());
            return recorded.map(record -> new VerifiedRepair(repairs, record, inputs, build)).orElse(null);
        } catch (IOException | RuntimeException e) {
            if (e instanceof InterruptedIOException || Thread.currentThread().isInterrupted()) throw e;
            log.warn("Discarding optional structural repair for staged merge {}: {}", cycleId, e.toString());
            return null;
        }
    }

    private void verifyInputs(Path tree, Map<String, String> expected, String message) throws IOException {
        var actual = CompileProbeWorkspace.inputDigests(tree, fileRoleClassifier);
        if (!expected.equals(actual)) {
            var paths = new TreeSet<>(expected.keySet());
            paths.addAll(actual.keySet());
            paths.removeIf(path -> Objects.equals(expected.get(path), actual.get(path)));
            throw new IOException(message + " at " + paths.first());
        }
    }

    private void publishStaged(StagedMergeAttempt staged, String outputPath, MergeRollbackPoint rollbackPoint,
                               KernelArtifactPublisher.VerifiedTree tree, LegacyMergeObserver.Staged observation,
                               LegacyMergeObserver.Manifest manifest) throws IOException {
        staged.publicationStarted = true;
        try {
            if (kernelPublisher == null) {
                mergeRollbackService.publishVerified(rollbackPoint, outputPath, fileService, tree.writes(), tree.deletions());
            } else {
                kernelPublisher.publishMerge(fileService.resolveSecurePath(outputPath), tree, observation, manifest);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                verifyInputs(fileService.resolveSecurePath(outputPath), tree.baseline(), "Live inputs differ after failed publication");
                staged.publicationStarted = false;
            } catch (IOException | RuntimeException verificationFailure) {
                failure.addSuppressed(verificationFailure);
            }
            throw failure;
        }
    }

    private void includeRepairs(String mergeTree, StructuralTreeRepair.StagedRepairs repairs,
                                Map<String, String> original, Set<String> added,
                                Map<String, String> writes, Set<String> deletions) throws IOException {
        for (var entry : repairs.original().entrySet()) {
            var path = entry.getKey();
            if (!original.containsKey(path)) {
                original.put(path, entry.getValue().orElse(""));
                if (entry.getValue().isEmpty()) added.add(path);
            }
            var stagedPath = mergeTree + "/" + path;
            if (fileService.exists(stagedPath)) {
                writes.put(path, fileService.readFile(stagedPath));
                deletions.remove(path);
            } else {
                writes.remove(path);
                deletions.add(path);
            }
        }
    }

    private void verifyStagedChanges(MergeRollbackPoint baseline, String outputPath, String mergeTree,
                                     Map<String, String> writes, Set<String> deletions) throws IOException {
        var root = fileService.getRootDir();
        var output = fileService.resolveSecurePath(outputPath);
        CompileProbeWorkspace.validatePath(root.toString(), root.relativize(output).toString());
        for (var entry : baseline.originalContents().entrySet()) {
            var path = entry.getKey();
            CompileProbeWorkspace.validatePath(output.toString(), path);
            CompileProbeWorkspace.validatePath(mergeTree, path);
            String live = outputPath + "/" + path;
            boolean liveMatches = baseline.newlyAddedPaths().contains(path) ? !fileService.exists(live)
                    : entry.getValue().equals(fileService.readFile(live));
            String staged = mergeTree + "/" + path;
            boolean stagedMatches = deletions.contains(path) ? !fileService.exists(staged)
                    : writes.get(path).equals(fileService.readFile(staged));
            if (!liveMatches || !stagedMatches) {
                throw new IOException("Merge inputs changed during staged build at " + path);
            }
        }
    }

    /**
     * T1-EH: probes every deferred ACCEPTED mutation against the current on-disk state. A
     * "deferred" mutation is one whose variants originate from a cycle other than the current
     * one — meaning its ACCEPTED decision was made by EvaluationAgent's compile probe (T1-EC)
     * in a prior cycle, against a now-stale codebase. Mutations that no longer compile are
     * marked REJECTED via {@link MutationSnapshotService#markMutationRejected} so the main
     * merge loop skips them. The probe rolls itself back regardless of result so the merge
     * loop runs against unmodified output.
     */
    /**
     * T2-EW: a test source proposed for a goal whose specification never asked for tests.
     *
     * <p>On such a goal a self-authored test can satisfy nothing and can break everything. Nothing
     * executes it in flight — the per-cycle probe compiles main only (T4-BN-2 was reverted after
     * git-bisect pinned a "nothing fulfills" cliff to compiling tests in-cycle: cannot-find-symbol
     * 61 → 1534, OK-ratio 0.60 → 0.26) — and the completion-edge test gate abstains when the spec
     * asks for none. But {@code mvn package} still COMPILES tests, so a stale one fails packaging.
     *
     * <p>Measured in run {@code 2026-07-27_21-27-38}: the tree compiled, the entry point was in
     * place, and packaging died on 11+ occurrences of {@code no suitable constructor found for
     * Member(String,String)} across three self-authored test classes — a MAIN change removed the
     * constructor, which is why T4-BN-3's widened probe (mutation touches {@code src/test}) never
     * applied. Runs 2, 16 and 17 died in the same trap.
     *
     * <p>{@code BrokenTestQuarantine} repairs exactly this, and it is enabled — but it hangs off
     * the package gate at the closure edge, which ran zero times in that 78-cycle run. Not
     * merging the file is the same policy applied where it cannot be missed.
     *
     * <p>Self-gating: a specification that asks for tests keeps every one of them, and the check
     * is off unless {@code autobuilder.build.skip-unrequested-tests} is on.
     */
    boolean isUnrequestedTestSource(String path, CycleContextData context) {
        if (false) return false;
        String spec = context != null ? context.currentGoalDescription() : null;
        if (spec == null || spec.isBlank()) {
            spec = goalPlannerService.specification();
        }
        return UnrequestedTestSourcePolicy.isUnrequested(path, spec);
        }

    private boolean reprobeDeferredMutations(CycleContextData context, Set<String> allPaths, List<String> alreadyMergedCycles,
                                             Set<String> deletionOnly) {
        if (!buildExecutor.isEnabled() || allPaths == null || allPaths.isEmpty() && deletionOnly.isEmpty()) return false;

        Set<String> deferredCycles = new LinkedHashSet<>(deletionOnly);
        deferredCycles.remove(context.cycleName());
        for (String path : allPaths) {
            List<FileVariant> variants;
            try {
                variants = fileVariantCollector.collect(path, alreadyMergedCycles, context.currentSubGoalId());
            } catch (IOException e) {
                continue;
            }
            for (FileVariant v : variants) {
                if (v.originCycleId() != null && !v.originCycleId().equals(context.cycleName())) {
                    deferredCycles.add(v.originCycleId());
                }
            }
        }

        boolean anyRejected = false;
        for (String deferredCycleId : deferredCycles) {
            if (probeAndMaybeReject(context, deferredCycleId)) {
                anyRejected = true;
            }
        }
        return anyRejected;
    }

    private boolean probeAndMaybeReject(CycleContextData context, String deferredCycleId) {
        EvolutionOutcome probeOutcome = buildProbeOutcome(deferredCycleId);
        if (probeOutcome == null) return false;

        CycleContextData probeContext = context.withEvolutionOutcome(probeOutcome);
        // T1-EH re-probe verifies that a deferred ACCEPTED mutation still compiles. The injector
        // must NOT fire here: a deterministic fix would leak into the current cycle and mask the
        // stale-mutation signal we want — MergeAgent should mark the deferred mutation REJECTED
        // cleanly rather than have it auto-patched.
        CompileProbeService.ProbeResult probe = compileProbeService.probeIsolated(probeContext, false);
        if (probe == null) return false;

        if (probe.outcome().result() == BuildResult.COMPILE_ERROR) {
            log.info("T1-EH: deferred mutation {} fails re-probe — marking REJECTED. stderr: {}",
                    deferredCycleId, probe.outcome().stderrTail());
            mutationSnapshotService.markMutationRejected(deferredCycleId);
            return true;
        }

        // COMPILE_OK leaves files on disk — roll back so the actual merge runs against the
        // original output state and produces normal merge semantics.
        if (probe.rollbackPoint() != null) {
            compileProbeService.rollback(probe.rollbackPoint(), context.outputPath());
        }
        return false;
    }

    private EvolutionOutcome buildProbeOutcome(String cycleId) {
        try {
            List<FileInfo> files = fileService.listFiles("mutations/" + cycleId);
            List<FileMutation> mutations = new ArrayList<>();
            for (FileInfo info : files) {
                String relPath = info.getName().replace('\\', '/');
                if ("meta.json".equals(relPath)) continue;
                String content = fileService.readString("mutations/" + cycleId + "/" + relPath);
                mutations.add(new FileMutation(relPath, content));
            }
            List<String> deletions = List.of();
            var meta = mutationSnapshotService.readMutationMeta("mutations/" + cycleId + "/meta.json");
            if (meta != null && meta.evolutionOutcome() != null && meta.evolutionOutcome().deletedFiles() != null) {
                deletions = meta.evolutionOutcome().deletedFiles();
            }
            if (mutations.isEmpty() && deletions.isEmpty()) return null;
            return new EvolutionOutcome(mutations, deletions, "T1-EH re-probe of " + cycleId, "");
        } catch (IOException e) {
            log.warn("T1-EH: could not assemble re-probe outcome for cycle {}: {}", cycleId, e.getMessage());
            return null;
        }
    }

    /**
     * T1-DY: persistent goal-entity mutations gated on the post-merge build gate confirming
     * the merge survives. Called only when {@code !rolledBackThisCycle && !successfullyMergedPaths.isEmpty()}.
     * <p>
     * Was previously called BEFORE the build gate (MergeAgent:175-189), causing rolled-back
     * cycles to leave behind {@code mergeCount > 0} and {@code recordMergedFiles} entries that
     * survived rollback and tricked T3-BL's criteria-banked early-exit into firing on phantom
     * progress (observed 2026-05-07 01:38 run, ended GOAL_FULFILLED with empty output/).
     */
    private void commitMergeState(CycleContextData context, List<String> mergedPaths, int mergedFileCount) {
        if (mergedFileCount > 0) {
            goalPlannerService.incrementGoalMergeCount(context.currentSubGoalId());
        }
        goalPlannerService.recordMergedFiles(context.currentSubGoalId(), mergedPaths);
        // T6-T: the candidate's test run is the tree's now -- the baseline the next candidate is held to.
        if (testRunGate != null) testRunGate.candidateMerged();
        if (behaviourLogger != null) {
            behaviourLogger.mutationMerged(
                    context.cycleName(),
                    context.lastEvolutionFingerprint(),
                    mergedPaths
            );
        }
    }

    private CycleContextData requestBuildFix(CycleContextData context, BuildOutcome outcome,
                                             List<String> paths, boolean buildConfigMutation) {
        blockerSubgoalInjector.injectBuildFixSubgoalIfAbsent(outcome, paths, context.sameFailureStreak(),
                context.sameFailureStreakKey());
        if (!buildConfigMutation) return context;
        int attempts = context.consecutiveBuildFixAttempts() + 1;
        log.debug("T1-DQ: consecutiveBuildFixAttempts now {}", attempts);
        return context.withConsecutiveBuildFixAttempts(attempts);
    }

    // T1-DQ: check whether the merge attempted a build-config change.
    private boolean touchesBuildConfig(List<String> mergedPaths) {
        if (mergedPaths == null) return false;
        return mergedPaths.stream().anyMatch(p -> p != null
                && fileRoleClassifier.rolesOf(p).contains(FileRole.BUILD_DESCRIPTOR));
    }

    /**
     * Apply every deletion the merged mutation(s) asked for: this cycle's own outcome, plus the
     * recorded outcome of each contributing cycle (a deferred mutation merges from its
     * {@code meta.json}, where its delete list survives). Only files that exist are touched; each
     * original is captured into {@code originalContents} first so the build gate's rollback can
     * put it back.
     *
     * @return the paths removed from {@code output/}
     */
    private Set<String> applyDeletions(Set<String> contributingCycles, String outputPath,
                                       Map<String, String> originalContents,
                                       Map<String, Set<String>> contributingDeletions,
                                       Map<String, LegacyJournalContributors.Pending> journalSelection)
            throws IOException {
        Map<String, Set<String>> asked = deletionsAsked(contributingCycles, journalSelection);
        Set<String> deleted = new LinkedHashSet<>();
        for (var entry : asked.entrySet()) {
            String path = entry.getKey();
            if (path == null || path.isBlank()) continue;
            CompileProbeWorkspace.validatePath(outputPath, path);
            if (protectedPaths != null && (protectedPaths.refuse("the merge", path)
                    || protectedPaths.refuseDelete("the merge", path))) continue;
            String rel = outputPath + "/" + path;
            if (!fileService.exists(rel)) continue;
            if (!originalContents.containsKey(path)) {
                originalContents.put(path, fileService.readString(rel));
            }
            fileService.deleteFile(rel);
            deleted.add(path);
            for (var contributor : entry.getValue()) {
                contributingDeletions.computeIfAbsent(contributor, ignored -> new LinkedHashSet<>()).add(path);
            }
        }
        if (!deleted.isEmpty()) {
            log.info("merge: deleted {} path(s) the mutation asked to remove: {}", deleted.size(), deleted);
        }
        return deleted;
    }

    /**
     * The paths the given contributing cycles ask the merge to delete, each with the cycles that ask: from the
     * journal's proposals, or from each cycle's recorded mutation, which must still be accepted and unmerged.
     */
    private Map<String, Set<String>> deletionsAsked(Set<String> contributingCycles,
                                                    Map<String, LegacyJournalContributors.Pending> journalSelection)
            throws IOException {
        Map<String, Set<String>> asked = new LinkedHashMap<>();
        for (String cycle : contributingCycles) {
            if (cycle == null || cycle.isBlank()) continue;
            if (journalSelection != null) {
                var proposal = journalSelection.get(cycle);
                if (proposal != null) addDeletionRequests(asked, List.copyOf(proposal.deletions()), cycle);
                continue;
            }
            CycleContextData meta = mutationSnapshotService.readMutationMeta("mutations/" + cycle + "/meta.json");
            if (meta == null || meta.merged() || meta.mutationState() != MutationAcceptanceState.ACCEPTED) {
                throw new IOException("Merge contribution is no longer accepted: " + cycle);
            }
            if (meta.evolutionOutcome() != null && meta.evolutionOutcome().deletedFiles() != null) {
                addDeletionRequests(asked, meta.evolutionOutcome().deletedFiles(), cycle);
            }
        }
        return asked;
    }

    private void addDeletionRequests(Map<String, Set<String>> requests, List<String> paths, String cycle) {
        for (var path : paths) requests.computeIfAbsent(path, ignored -> new LinkedHashSet<>()).add(cycle);
    }

    @Override
    public String name() {
        return "merge";
    }

    @Override
    public String role() {
        return "merge";
    }

    @Override
    public Set<SignalType> getSupportedSignals() {
        return BasicSignals.MERGE_SIGNALS;
    }

}
