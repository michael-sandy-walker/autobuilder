package com.walpro.autobuilder.core.build;

import com.walpro.autobuilder.capability.adapter.LegacyEvaluationObserver;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.FixProposal;
import com.walpro.autobuilder.core.build.inject.InjectorFixRecord;
import com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * T1-EC: tentative-merge probe. Writes the proposed mutation files to {@code output/} and runs
 * the configured build command. On COMPILE_OK the files stay on disk so the LLM evaluator (and
 * later, MergeAgent's commit phase) sees real on-disk state without a redundant write+compile
 * round-trip. On COMPILE_FAIL the files are rolled back to their pre-probe content so the
 * working tree is clean for the next attempt.
 *
 * <p>Cheap-before-expensive: a local {@code mvn compile} is far cheaper than an LLM evaluation
 * call. Running the compile first lets us reject mutations that don't compile without ever
 * paying for an LLM call — and avoids an entire wasted merge-and-rollback cycle.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CompileProbeService {

    private final FileService fileService;
    private final MergeRollbackService mergeRollbackService;

    /** T4-CQ: operator-declared paths no writer may touch; optional in narrow tests. */
    @Autowired(required = false)
    private ProtectedPaths protectedPaths;

    /** T4-CQ: notes a failure that keeps recurring; optional in narrow tests. */
    @Autowired(required = false)
    private GrindDetector grindDetector;
    @Autowired(required = false)
    private LegacyEvaluationObserver kernelEvaluationObserver;

    private final BuildExecutor buildExecutor;
    private final CompileFixInjector compileFixInjector;
    private final PackageFragmentationCheck packageFragmentationCheck;
    private final TestDependencyEnsurer testDependencyEnsurer;

    @Setter
    @Value("${autobuilder.build.isolate-deferred-probes:false}")
    private boolean isolateDeferredProbes;

    @Value("${file.base-path:}")
    private String fileBasePath;

    /**
     * T4-BN-3 (scoped probe): build command used when the staged mutation ITSELF touches test
     * sources. The blanket T4-BN-2 flip (every probe compiles tests) was the bisect-confirmed
     * regression behind the 06-17→06-23 fulfillment cliff and stays reverted — but with a
     * main-only probe a mutation that writes a broken test file passes COMPILE_OK and the break
     * merges silently, surfacing only at the completion edge where the loop cannot iterate on it
     * (run 17, 2026-07-06: tests born broken at 15:03, 18 min of closure churn, false give-up on
     * a runtime-correct artifact). Scoping the wider compile to test-touching mutations gives
     * test edits an in-cycle gradient while main-only mutations keep the main-only probe — the
     * freeze mechanism (good main work rejected over test breakage) cannot recur.
     */
    @Setter
    @Value("${autobuilder.build.test-scope-command:mvn test-compile}")
    private String testScopeCommand = "mvn test-compile";

    /** T4-BH: optional behaviour trace logger — emits {@code package_fragmentation_detected} on probe-time gate. */
    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T2-EF: optional run-level recurring-defect tracker, fed the post-inner-loop residual. */
    @Setter
    @Autowired(required = false)
    private RecurringDefectTracker recurringDefectTracker;

    /**
     * Outcome of one probe call. {@code appliedFixes} carries any deterministic compile fixes the
     * injector applied during this call (empty when none). On the re-probe path, the rollback point
     * is {@code null} if the second build still failed (files already rolled back), or set to the
     * extended snapshot covering both LLM and injector files when the second build cleared.
     */
    public record ProbeResult(BuildOutcome outcome, MergeRollbackPoint rollbackPoint, List<FixProposal> appliedFixes,
                              PackageFragmentationCheck.Conflict fragmentationConflict, UUID kernelBuildCandidateId,
                              boolean untrackedBuildChanges) {
        public ProbeResult(BuildOutcome outcome, MergeRollbackPoint rollbackPoint, List<FixProposal> appliedFixes,
                           PackageFragmentationCheck.Conflict fragmentationConflict, UUID kernelBuildCandidateId) {
            this(outcome, rollbackPoint, appliedFixes, fragmentationConflict, kernelBuildCandidateId, false);
        }

        public ProbeResult(BuildOutcome outcome, MergeRollbackPoint rollbackPoint, List<FixProposal> appliedFixes,
                           PackageFragmentationCheck.Conflict fragmentationConflict) {
            this(outcome, rollbackPoint, appliedFixes, fragmentationConflict, null);
        }

        public ProbeResult(BuildOutcome outcome, MergeRollbackPoint rollbackPoint) {
            this(outcome, rollbackPoint, List.of(), null);
        }
        public ProbeResult(BuildOutcome outcome, MergeRollbackPoint rollbackPoint, List<FixProposal> appliedFixes) {
            this(outcome, rollbackPoint, appliedFixes, null);
        }
        public ProbeResult {
            appliedFixes = appliedFixes == null ? List.of() : List.copyOf(appliedFixes);
        }
        public boolean filesOnDisk() {
            return rollbackPoint != null;
        }
    }

    /**
     * Probes whether the proposed mutation in {@code context} compiles.
     *
     * <p>Returns:
     * <ul>
     *   <li>{@link BuildResult#SKIPPED} (no rollback point) when the build executor is disabled
     *       or there are no files to probe — caller should proceed as if no probe ran.</li>
     *   <li>{@link BuildResult#COMPILE_OK} (rollback point set) — files are on disk and ready
     *       for evaluation/merge. Caller is responsible for either keeping them (on accept) or
     *       passing the rollback point back to {@link #rollback} (on reject).</li>
     *   <li>{@link BuildResult#COMPILE_ERROR} (no rollback point — already restored) — files
     *       were rolled back to their pre-probe content. Caller should treat as REJECTED.</li>
     * </ul>
     */
    public ProbeResult probe(CycleContextData context) {
        return probe(context, true);
    }

    /**
     * Probe with explicit injector control. Pass {@code allowInjection = false} from contexts
     * where the injector must not fire — notably MergeAgent's deferred-mutation re-probe, where
     * a fix would leak into the current cycle and the deferred mutation should be rejected
     * cleanly rather than masked.
     */
    public ProbeResult probe(CycleContextData context, boolean allowInjection) {
        return !allowInjection && isolateDeferredProbes
                ? probeIsolated(context, false) : probe(context, allowInjection, false);
    }

    /**
     * Compiles the candidate and any injector edits in a disposable output copy.
     * Returns the build outcome and proposed fixes after disposing of that copy.
     */
    public ProbeResult probeIsolated(CycleContextData context, boolean allowInjection) {
        if (!buildExecutor.isEnabled()) {
            return new ProbeResult(BuildOutcome.skipped("build executor disabled"), null);
        }
        try (var workspace = openWorkspace(context)) {
            var result = probeInWorkspace(context, workspace, allowInjection);
            return new ProbeResult(result.outcome(), null, result.appliedFixes(),
                    result.fragmentationConflict(), result.kernelBuildCandidateId(), result.untrackedBuildChanges());
        } catch (IOException | RuntimeException e) {
            log.warn("Isolated compile probe could not run for {}: {}", context.cycleName(), e.toString());
            return new ProbeResult(BuildOutcome.skipped("isolated workspace could not be probed"), null);
        }
    }

    public CompileProbeWorkspace openWorkspace(CycleContextData context) throws IOException {
        return CompileProbeWorkspace.copy(fileService.getRootDir(), fileService.resolveSecurePath(context.outputPath()));
    }

    /** The caller owns the workspace through the evaluation gates and afterwards disposes it. */
    public ProbeResult probeInWorkspace(
            CycleContextData context, CompileProbeWorkspace workspace, boolean allowInjection
    ) {
        return probe(context.withOutputPath(workspace.directory().toString()), allowInjection, true);
    }

    /** Mirrors accepted repairs to the mutation staging area for the same-cycle merge. */
    public void stageAcceptedRepairs(
            CycleContextData context, CompileProbeWorkspace workspace, List<FixProposal> fixes
    ) throws IOException {
        if (fixes.isEmpty()) return;
        var stage = resolveMutationDirectory(context);
        var project = fileService.getRootDir();
        var directory = fileService.resolveSecurePath(stage);
        CompileProbeWorkspace.validatePath(project.toString(), project.relativize(directory).toString());
        var stagePath = directory.toString();
        var repaired = new LinkedHashSet<String>();
        for (var fix : fixes) {
            for (var mutation : fix.mutations()) {
                if (mutation != null && mutation.path() != null && mutation.content() != null) {
                    repaired.add(mutation.path());
                }
            }
        }
        for (String path : repaired) {
            CompileProbeWorkspace.validatePath(stagePath, path);
            CompileProbeWorkspace.validatePath(workspace.directory().toString(), path);
            fileService.writeFile(stage + "/" + path, fileService.readFileResolved(workspace.directory().resolve(path)));
        }
    }

    private String resolveMutationDirectory(CycleContextData context) {
        return context.evolutionRanThisCycle() || context.mutationPath() == null || context.mutationPath().isBlank()
                ? "mutations/" + context.cycleName() : context.mutationPath();
    }

    private ProbeResult probe(CycleContextData context, boolean allowInjection, boolean isolated) {
        if (!buildExecutor.isEnabled()) {
            return new ProbeResult(BuildOutcome.skipped("build executor disabled"), null);
        }

        List<FileMutation> mutations = context.evolutionOutcome() != null
                ? context.evolutionOutcome().addedOrChangedFiles()
                : null;
        List<String> deletions = context.evolutionOutcome() != null
                && context.evolutionOutcome().deletedFiles() != null
                ? context.evolutionOutcome().deletedFiles()
                : List.of();
        if (mutations == null) mutations = List.of();
        if (mutations.isEmpty() && deletions.isEmpty()) {
            return new ProbeResult(BuildOutcome.skipped("no changed files in evolution outcome"), null);
        }

        String outputPath = context.outputPath();
        String cycleId = context.cycleName() + "-probe";

        // T4-BH: single write-time gate for the "no two .java files declare the same top-level
        // simple name under different packages" invariant. Runs BEFORE we write any file —
        // covers the normal evolution path (called from EvaluationAgent) and MergeAgent's T1-EH
        // re-probe transitively. A conflict short-
        // circuits with FRAGMENTATION_REJECTED; no build runs, no rollback point is needed
        // because the working tree is unchanged.
        Map<String, String> proposedFiles = new LinkedHashMap<>();
        for (FileMutation mutation : mutations) {
            if (mutation == null || mutation.path() == null || mutation.content() == null) continue;
            proposedFiles.put(mutation.path(), mutation.content());
        }
        Optional<PackageFragmentationCheck.Conflict> fragmentation =
                packageFragmentationCheck.check(proposedFiles, outputPath, deletions);
        if (fragmentation.isPresent()) {
            PackageFragmentationCheck.Conflict c = fragmentation.get();
            String desc = String.format(
                    "T4-BH: package fragmentation — type %s already exists at %s; rejecting fragmenting file %s",
                    c.simpleName(), c.existingPath(), c.candidatePath());
            log.warn("{}", desc);
            if (behaviourLogger != null) {
                behaviourLogger.packageFragmentationDetected(
                        context.cycleName(), c.simpleName(), c.existingPath(), c.candidatePath());
            }
            BuildOutcome outcome = new BuildOutcome(
                    BuildResult.FRAGMENTATION_REJECTED, desc, 0L, "", context.cycleName());
            // T2-DZ: carry the structured conflict so EvaluationAgent can record planning-time
            // feedback — the probe veto alone leaves the planner re-proposing the same relocation.
            return new ProbeResult(outcome, null, List.of(), c);
        }

        Map<String, String> originalContents = new LinkedHashMap<>();
        Set<String> newlyAddedPaths = new LinkedHashSet<>();

        try {
            for (FileMutation mutation : mutations) {
                if (mutation == null || mutation.path() == null || mutation.content() == null) continue;
                if (isolated) CompileProbeWorkspace.validatePath(outputPath, mutation.path());
                String relPath = outputPath + "/" + mutation.path();
                // T1-FE: capture the original only on FIRST touch — the LLM emits the same path
                // twice in one response often enough that the second iteration would otherwise
                // read back the just-staged content and record IT as "original"; the rollback then
                // writes the rejected mutation into the baseline permanently (2026-07-03 field
                // wedge: poisoned BookController referenced a deleted BookService, every later
                // probe failed on the baseline, zero merges for 45 min). Same guard as the
                // injector inner loop below.
                // T4-CQ: a protected path is never staged -- the candidate is judged without it.
                if (protectedPaths != null && protectedPaths.refuse("the compile probe", mutation.path(), mutation.content())) {
                    continue;
                }
                if (!originalContents.containsKey(mutation.path())) {
                    boolean existed = fileService.exists(relPath);
                    originalContents.put(mutation.path(), existed ? fileService.readString(relPath) : "");
                    if (!existed) {
                        newlyAddedPaths.add(mutation.path());
                    }
                }
                Path outputFile = fileService.resolveSecurePath(relPath);
                fileService.writeFileResolved(outputFile, mutation.content());
            }
            // A delete directive is part of the candidate: the tree the compiler sees must be the
            // tree the mutation describes. The original goes into the rollback point like any
            // overwritten file, so a rejected probe puts it back. Until 2026-09-14 deletions were
            // never staged, so a mutation that removed one of two parallel stores was compiled and
            // judged with both present.
            for (String deleted : deletions) {
                if (deleted == null || deleted.isBlank()) continue;
                if (isolated) CompileProbeWorkspace.validatePath(outputPath, deleted);
                String relPath = outputPath + "/" + deleted;
                if (!fileService.exists(relPath)) continue;
                if (!originalContents.containsKey(deleted)) {
                    originalContents.put(deleted, fileService.readString(relPath));
                }
                fileService.deleteFile(relPath);
            }
        } catch (IOException e) {
            log.warn("T1-EC: probe write failed: {}", e.getMessage());
            // Best-effort restore of any files we managed to write before the IOException.
            MergeRollbackPoint partial = mergeRollbackService.snapshot(cycleId, originalContents, newlyAddedPaths);
            if (!isolated) {
                try { mergeRollbackService.rollback(partial, outputPath, fileService); } catch (Exception ignored) {}
            }
            return new ProbeResult(BuildOutcome.skipped("probe write failed: " + e.getMessage()), null);
        }

        MergeRollbackPoint rollbackPoint = mergeRollbackService.snapshot(cycleId, originalContents, newlyAddedPaths);
        // T4-BN-3 scoped probe: a mutation that touches test sources is probed with the wider
        // test-compile command so its own test break is visible THIS cycle; everything else keeps
        // the main-only command (the reverted T4-BN-2 blanket flip must not sneak back in).
        boolean touchesTestSources = proposedFiles.keySet().stream()
                .anyMatch(CompileProbeService::isTestSourcePath);
        boolean confinedToTestSources = touchesTestSources && proposedFiles.keySet().stream()
                .allMatch(CompileProbeService::isTestSourcePath);
        String probeCommand = touchesTestSources ? testScopeCommand : null;
        UUID kernelBuildCandidateId = kernelEvaluationObserver == null
                ? null : kernelEvaluationObserver.matchBuildInput(context);
        BuildOutcome outcome = executeProbe(outputPath, cycleId, probeCommand, isolated);
        log.info("T1-EC: probe result={} ({} files written{}{})", outcome.result(), originalContents.size(),
                deletions.isEmpty() ? "" : ", " + deletions.size() + " deleted",
                touchesTestSources ? ", test-scoped probe" : "");
        emitBuildFixAttempt(context.cycleName(), "probe", 0, null, outcome);

        // T4-BN-2 follow-up: a compile failure confined to test sources (main compiles clean) must
        // STEER, not GATE. Keep the mutation on disk (like COMPILE_OK) so main evolution proceeds and
        // tests can iterate; the outcome still carries the test stderr, which BuildResultPromptBlock
        // surfaces next cycle. The completion-edge gates are the backstop that tests really pass.
        boolean untrackedBuildChanges = false;
        if (outcome.result() == BuildResult.COMPILE_ERROR
                && TestOnlyCompileFailure.isTestOnly(outcome)) {
            // T4-BN-3 deterministic slice: the dominant test-only break is missing test deps
            // (cannot find symbol: Test/Mock/ExtendWith). Add the project's test starter to the pom
            // deterministically so the NEXT probe can resolve them — idempotent, persists on disk,
            // and unconditional: whether THIS mutation steers or gates below only decides what
            // happens to the mutation itself, not whether the pom fix should land. Previously this
            // only ran on the steer branch, so a mutation whose OWN staged test broke (the gate
            // branch) never got the deterministic fix and had to rely on the LLM noticing and
            // fixing the missing dependency from prose alone (observed live 2026-07-07).
            if (isolated && allowInjection) {
                var repaired = tryStagedTestDependencyRepair(context, outcome, outputPath, cycleId, probeCommand,
                        originalContents, newlyAddedPaths);
                if (repaired != null) {
                    observeResidual(context, repaired.outcome(), repaired.appliedFixes(), proposedFiles);
                    return repaired;
                }
            } else if (!isolated) {
                untrackedBuildChanges = testDependencyEnsurer.ensure();
            }

            // T4-BN-3: a mutation consisting ONLY of test sources that themselves fail to compile
            // sacrifices no main work when rejected — steering it through would merge a born-broken
            // test (the run-17 trap). Gate it: fall through to the reject path, where the injector
            // chain gets a shot at the missing-import class first and the diagnostics reach the
            // next prompt. A MIXED mutation keeps the steer path — its main work stays protected.
            boolean stagedTestSourceBroken = confinedToTestSources
                    && anyStagedTestPathInErrors(outcome.stderrTail(), proposedFiles.keySet());
            if (!stagedTestSourceBroken) {
                log.info("T4-BN-2: probe failure is TEST-ONLY (main compiles) — keeping mutation, surfacing as steering");
                observeResidual(context, outcome, List.of(), proposedFiles);
                return new ProbeResult(outcome, rollbackPoint, List.of(), null, null, untrackedBuildChanges);
            }
            log.info("T4-BN-3: test-only mutation breaks its own staged test sources — gating instead of steering");
        }

        if (outcome.result() == BuildResult.COMPILE_ERROR) {
            ProbeResult injected = allowInjection
                    ? tryInjectAndReProbe(context, outcome, outputPath, cycleId, originalContents, newlyAddedPaths,
                            probeCommand, proposedFiles.keySet(), isolated)
                    : null;
            if (injected != null) {
                // T2-EF: feed the run-level recurring-defect tracker with the POST-inner-loop
                // residual — a solved-but-recurring fix the inner loop handles does not count as
                // the dominant defect, and a green re-probe records its fixes as standing knowledge.
                observeResidual(context, injected.outcome(), injected.appliedFixes(), proposedFiles);
                return new ProbeResult(injected.outcome(), injected.rollbackPoint(), injected.appliedFixes(),
                        injected.fragmentationConflict(), injected.kernelBuildCandidateId(), untrackedBuildChanges);
            }
            // No fix or fix-write failed — restore so the working tree is clean for the next attempt.
            if (!isolated) {
                mergeRollbackService.rollback(rollbackPoint, outputPath, fileService);
            }
            observeResidual(context, outcome, List.of(), proposedFiles);
            return new ProbeResult(outcome, null, List.of(), null, kernelBuildCandidateId, untrackedBuildChanges);
        }

        // COMPILE_OK (or TIMEOUT/SKIPPED): leave files on disk; caller decides what to do next.
        observeResidual(context, outcome, List.of(), proposedFiles);
        return new ProbeResult(outcome, rollbackPoint, List.of());
    }

    /** A dependency change can leave the probe only as a recorded repair that compiled. */
    private ProbeResult tryStagedTestDependencyRepair(CycleContextData context, BuildOutcome failure, String tree,
                                                      String cycleId, String command, Map<String, String> original,
                                                      Set<String> newlyAdded) {
        String path = "pom.xml";
        String target = tree + "/" + path;
        if (protectedPaths != null && protectedPaths.refuse("the test-dependency repair", path)) return null;
        String before;
        try {
            CompileProbeWorkspace.validatePath(tree, path);
            if (!fileService.exists(target)) return null;
            before = fileService.readFile(target);
        } catch (IOException e) {
            log.debug("Skipping staged dependency repair: {}", e.getMessage());
            return null;
        }
        var after = TestDependencyEnsurer.injectTestStarterIfNeeded(before);
        if (after.isEmpty()) return null;

        var kind = BuildErrorClassifier.classify(failure.stderrTail()).kind();
        var record = new InjectorFixRecord("test-dependency-steering",
                kind, "spring-boot-starter-test", List.of(path), "Add the test starter required by the staged tests");
        var proposal = new FixProposal(List.of(new FileMutation(path, after.get())), record);
        try {
            fileService.writeFile(target, after.get());
            var rebuilt = executeProbe(tree, cycleId, command, true);
            emitBuildFixAttempt(context.cycleName(), "inner-loop", 1, proposal, rebuilt);
            if (rebuilt.result() == BuildResult.COMPILE_OK) {
                original.putIfAbsent(path, before);
                return new ProbeResult(rebuilt, mergeRollbackService.snapshot(cycleId, original, newlyAdded), List.of(proposal));
            }
        } catch (IOException e) {
            log.warn("Staged dependency repair could not be written: {}", e.toString());
        }
        try {
            fileService.writeFile(target, before);
            return null;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Could not discard staged dependency repair", e);
        }
    }

    private BuildOutcome executeProbe(String outputPath, String cycleId, String command, boolean isolated) {
        if (isolated) {
            return buildExecutor.executeIn(outputPath, cycleId, command);
        }
        return command == null ? buildExecutor.execute(fileBasePath, cycleId)
                : buildExecutor.execute(fileBasePath, cycleId, command);
    }

    /** True for a path under a {@code src/test} source tree (separator-tolerant). */
    static boolean isTestSourcePath(String path) {
        return path != null && path.replace('\\', '/').contains("src/test/");
    }

    /**
     * True when the failing build output names at least one of the staged test-source paths —
     * the discriminator between "the staged test work is itself broken" (gate it) and "the
     * failure is pre-existing breakage elsewhere under src/test" (steer; rejecting would discard
     * good staged work over someone else's break, the exact unfairness of the reverted T4-BN-2
     * blanket gate). Diagnostic paths are absolute, staged paths working-dir-relative, so the
     * test is suffix containment.
     */
    static boolean anyStagedTestPathInErrors(String stderr, Set<String> stagedPaths) {
        if (stderr == null || stderr.isBlank()) {
            return false;
        }
        String normalized = stderr.replace('\\', '/');
        return stagedPaths.stream()
                .filter(CompileProbeService::isTestSourcePath)
                .anyMatch(p -> normalized.contains(p.replace('\\', '/')));
    }

    /** T2-EF: hand the residual outcome to the recurring-defect tracker when one is wired. */
    private void observeResidual(CycleContextData context, BuildOutcome outcome, List<FixProposal> appliedFixes,
                                 Map<String, String> proposedFiles) {
        // T4-CQ: every failure signature of the residual build, for the grind detector -- with the
        // change's own files, which are rolled back by now (T4-DY: the failing line is read from them).
        if (grindDetector != null) {
            try {
                grindDetector.observeBuild(context.cycleName(), outcome, proposedFiles);
            } catch (RuntimeException e) {
                log.debug("T4-CQ: grind observe failed: {}", e.getMessage());
            }
        }
        if (recurringDefectTracker == null) return;
        try {
            recurringDefectTracker.observe(outcome, appliedFixes, context.currentSubGoalId(), context.cycleName());
        } catch (Exception e) {
            log.debug("T2-EF: recurring-defect observe failed: {}", e.getMessage());
        }
    }

    /**
     * T4-AN-6: inner build-fix chaining loop. Asks {@link CompileFixInjector} for a deterministic
     * fix, writes it to {@code output/} and {@code mutations/<cycleId>/} (so MergeAgent and
     * persistence see it), re-runs the build — and, while the build is still red and the chain
     * makes progress with writes it has not made before, repeats
     * against the <i>new</i> stderr. With several independent error classes present no single
     * fix can turn the build green (observed 2026-06-10: missing BookService + missing local
     * exceptions + missing member — four classes, so every one-shot fix "failed" and was
     * blacklisted); chaining lets each pass target the next class. The T2-DY ledger keeps
     * known-failed proposals out of the chain, which is what makes the loop safe.
     *
     * <p>Returns:
     * <ul>
     *   <li>{@code COMPILE_OK} {@link ProbeResult} with extended rollback + applied fixes when
     *       the chain clears the build.</li>
     *   <li>{@code COMPILE_ERROR} {@link ProbeResult} with files already rolled back and all
     *       applied fixes recorded — caller knows what was tried.</li>
     *   <li>{@code null} when no fix was produced at all or the first write failed — caller
     *       falls back to the original rollback-and-reject path.</li>
     * </ul>
     */
    private ProbeResult tryInjectAndReProbe(CycleContextData context,
                                            BuildOutcome firstOutcome,
                                            String outputPath,
                                            String cycleId,
                                            Map<String, String> originalContents,
                                            Set<String> newlyAddedPaths,
                                            String probeCommand,
                                            Set<String> llmStagedPaths,
                                            boolean isolated) {
        // T1-EO: directory holding the LLM mutations this injector fix augments. When evolution
        // ran this cycle the mutations live in mutations/<cycleId>/; otherwise they were carried
        // over from a prior cycle and live at context.mutationPath(). This mirrors
        // MutationSnapshotService.persistMutationState's resolution. context.mutationPath() is
        // only refreshed post-cycle by CyclePersistenceService, so within an evolution cycle it
        // still points at the PREVIOUS cycle — trusting it unconditionally mirrors the fix into
        // the wrong dir, and MergeAgent then re-reads the LLM's pre-injector variant from disk
        // and clobbers the injector edit (observed 2026-05-21: symbol-import fix lost on merge).
        String mutationDir = resolveMutationDirectory(context);

        List<FixProposal> applied = new ArrayList<>();
        // (proposal, the outcome of the re-probe right after it) — recorded post-rollback on the
        // failure path so the T2-DY ledger digests match what the next cycle reads from disk.
        List<Map.Entry<FixProposal, BuildOutcome>> attempts = new ArrayList<>();
        BuildOutcome currentOutcome = firstOutcome;
        MergeRollbackPoint extendedRollback = null;

        // The writes every pass made: a pass that writes exactly what an earlier one wrote changes nothing in
        // the tree, so its re-probe can only repeat. The termination argument below assumed the ledger
        // keeps repeats out; this makes it hold inside the chain (2026-10-04: with the chain always on, a
        // repeated proposal whose own diagnostic clears each pass ran 2.5 million passes in a test).
        java.util.Set<java.util.List<String>> writesSeen = new java.util.HashSet<>();
        for (int pass = 0; ; pass++) {
            Optional<FixProposal> proposalOpt = compileFixInjector.inject(currentOutcome.stderrTail(), context);
            if (proposalOpt.isEmpty()) break;
            FixProposal proposal = proposalOpt.get();
            // T4-CQ: a path the operator protected is not the loop's to write -- that file is left out, and the rest of
            // the fix is made. field78 (rule-extraction, 2026-10-18): the import a corrected candidate needed was
            // proposed for four files, one the protected specification test; the whole fix was dropped, the file that
            // needed the import never got it, and the right candidate was rolled back.
            if (protectedPaths != null) {
                List<FileMutation> allowed = proposal.mutations().stream().filter(m -> m == null
                        || !protectedPaths.refuse("the compile-fix injector", m.path())).toList();
                if (allowed.stream().noneMatch(m -> m != null && m.path() != null)) break;
                if (allowed.size() < proposal.mutations().size()) proposal = new FixProposal(allowed, proposal.record());
            }
            java.util.List<String> writes = proposal.mutations().stream()
                    .filter(m -> m != null && m.path() != null && m.content() != null)
                    .map(m -> m.path() + "\n" + m.content()).sorted().toList();
            if (!writesSeen.add(writes)) {
                log.info("CompileFixInjector: chain stopped -- rule={} proposed the same writes as an earlier pass",
                        proposal.record().rule());
                break;
            }
            try {
                for (FileMutation m : proposal.mutations()) {
                    if (m == null || m.path() == null || m.content() == null) continue;
                    if (isolated) CompileProbeWorkspace.validatePath(outputPath, m.path());
                    String relPath = outputPath + "/" + m.path();
                    // Capture original for rollback only the first time we touch a path this cycle.
                    if (!originalContents.containsKey(m.path())) {
                        boolean existed = fileService.exists(relPath);
                        originalContents.put(m.path(), existed ? fileService.readString(relPath) : "");
                        if (!existed) newlyAddedPaths.add(m.path());
                    }
                    // T4-CQ: an injector edit keeps a member-protected file's adopted declarations too.
                    String content = protectedPaths != null
                            ? protectedPaths.preserve("the compile-fix injector", m.path(), m.content()) : m.content();
                    fileService.writeFileResolved(fileService.resolveSecurePath(relPath), content);
                    // Mirror into the cycle's mutation dir so MergeAgent picks the file up alongside
                    // the LLM-produced mutations and the meta.json provenance can reference it.
                    if (!isolated) {
                        fileService.writeFile(mutationDir + "/" + m.path(), content);
                    }
                }
            } catch (IOException e) {
                log.warn("CompileFixInjector: write failed: {}", e.getMessage());
                if (applied.isEmpty()) return null;
                break;
            }

            extendedRollback = mergeRollbackService.snapshot(cycleId, originalContents, newlyAddedPaths);
            // Re-probe with the same command as the initial probe — a test-scoped probe whose fix
            // is re-checked main-only would go green while the staged test source is still broken.
            BuildOutcome secondOutcome = executeProbe(outputPath, cycleId, probeCommand, isolated);
            log.info("CompileFixInjector: re-probe after rule={} result={} (pass {})",
                    proposal.record().rule(), secondOutcome.result(), pass + 1);
            emitBuildFixAttempt(context.cycleName(), "inner-loop", pass + 1, proposal, secondOutcome);

            applied.add(proposal);
            attempts.add(Map.entry(proposal, secondOutcome));

            if (secondOutcome.result() == BuildResult.COMPILE_OK) {
                // T2-DY: record the successes so any prior blacklist for these proposals clears.
                for (Map.Entry<FixProposal, BuildOutcome> a : attempts) {
                    recordReProbeSafely(a.getKey(), a.getValue(), outputPath, context);
                }
                return new ProbeResult(secondOutcome, extendedRollback, applied);
            }

            // T3-BV: progress-based termination — the chain's binding rule. Progress means the
            // pass either removed its own targeted diagnostic (same measure the T2-DY ledger
            // uses — a closure walk legitimately reveals NEW errors while clearing old ones, so
            // total count alone is the wrong test) or strictly shrank the total error count
            // (covers token-less fixes like pom bootstraps). A pass that did neither
            // (wrong-package skeleton, hallucinated import) would spin on the same wall forever.
            // Termination: tokens are drawn from the finite set of symbols the project
            // references, the ledger blacklists repeat proposals, and resolvers return empty
            // when nothing matches — the chain cannot run unbounded.
            boolean targetedDiagnosticGone = fixTargetCleared(proposal, secondOutcome.stderrTail());
            boolean errorCountShrank = distinctErrorCount(secondOutcome) < distinctErrorCount(currentOutcome);
            currentOutcome = secondOutcome;
            if (!targetedDiagnosticGone && !errorCountShrank) {
                log.info("CompileFixInjector: chain stopped — no progress after rule={} (targeted diagnostic persists, error count not reduced)",
                        proposal.record().rule());
                break;
            }
        }

        if (applied.isEmpty()) return null;
        if (isolated) return new ProbeResult(currentOutcome, null, applied);

        // Chain stopped (no proposal or no progress), build still failing — restore working tree and
        // return the last (most informative) outcome with applied-fix provenance so the
        // evaluator/planner can see what was tried.
        //
        // T2-EZ: the LLM's own files go, but an injector-created type whose own compile diagnostic
        // cleared is partial progress the tree should keep. Measured over 26 field runs: of 185
        // skeletons the injector created, 175 were discarded here and 169 of those had provably
        // removed the diagnostic they targeted — so the "they did not green the build, therefore
        // they did not help" reading is wrong, and 43.6% of (run, token) pairs were then re-derived
        // in a later cycle to be discarded again, up to the T2-EN cap of 6.
        Set<String> preserved = selectPreservableInjectorFiles(
                applied, llmStagedPaths, newlyAddedPaths, currentOutcome, outputPath);
        mergeRollbackService.rollback(extendedRollback, outputPath, fileService, preserved);
        notePreservation(applied, llmStagedPaths, newlyAddedPaths, preserved);
        // T2-DY: record AFTER the rollback so the ledger snapshots the stable post-rollback content
        // (the original bytes the proposals reacted to) rather than the failed applied content. The
        // ledger keys blacklist invalidation off this digest, so it must match what the next cycle's
        // shouldSkip will read from disk — otherwise the blacklist self-clears on the rollback.
        for (Map.Entry<FixProposal, BuildOutcome> a : attempts) {
            recordReProbeSafely(a.getKey(), a.getValue(), outputPath, context,
                    createdFilesCarryingDiagnostics(a.getKey(), llmStagedPaths, newlyAddedPaths, currentOutcome));
        }
        return new ProbeResult(currentOutcome, null, applied);
    }

    /**
     * T2-EZ: of the files this probe's injector chain wrote, which should survive a rollback that
     * happens while the build is still red?
     *
     * <p>Four conditions, each earning its place:
     * <ul>
     *   <li><b>The injector created it, not the LLM.</b> A path the staged mutation also writes is
     *       the work being rejected; keeping it would merge by the back door.</li>
     *   <li><b>It did not exist before this probe.</b> An edit to a pre-existing file (a
     *       {@code symbol-import} adding a line to the LLM's controller) is a modification of
     *       rejected content, not a new type, and must be restored.</li>
     *   <li><b>Its own targeted diagnostic is gone from the FINAL stderr</b>, not merely from the
     *       re-probe right after it. The final output is the strictest available evidence that the
     *       type is genuinely resolved at the end of the chain, and it is the same test
     *       ({@link #fixTargetCleared}) the chain-progress rule and the T2-DY ledger already use —
     *       so a wrong-package or hallucinated skeleton, whose diagnostic persists, still goes.</li>
     *   <li><b>Keeping it would not fragment the tree.</b> Checked against the listing the tree
     *       will have after the rollback, because every candidate is still on disk at this moment.
     *       Candidates are checked against each other too: one chain has been observed creating the
     *       same exception type under two packages, and dropping both is the safe answer.</li>
     * </ul>
     *
     * <p>The T2-DY ledger is unaffected by construction: {@code recordReProbeSafely} already runs
     * after the rollback, so the digest it stores is whatever the next cycle will actually read —
     * preserved content included. And a preserved type stops appearing in the next build's errors
     * at all, so the resolver is never asked to re-derive it.
     */
    private Set<String> selectPreservableInjectorFiles(List<FixProposal> applied,
                                                       Set<String> llmStagedPaths,
                                                       Set<String> newlyAddedPaths,
                                                       BuildOutcome finalOutcome,
                                                       String outputPath) {
        if (applied == null || applied.isEmpty()) return Set.of();

        Map<String, String> candidates = new LinkedHashMap<>();
        for (FixProposal proposal : applied) {
            if (!fixTargetCleared(proposal, finalOutcome == null ? "" : finalOutcome.stderrTail())) continue;
            for (FileMutation m : proposal.mutations()) {
                if (m == null || m.path() == null) continue;
                if (llmStagedPaths != null && llmStagedPaths.contains(m.path())) continue;
                if (!newlyAddedPaths.contains(m.path())) continue;
                candidates.put(m.path(), m.content() == null ? "" : m.content());
            }
        }
        // T1-GE: a created file that is itself the location of a diagnostic in the final output
        // did not clear a defect, it moved one — the skeleton that removed "cannot find symbol
        // MemberRepository" by importing a package the project never declared is the observed case.
        // Keeping it would leave the live tree carrying a defect no later probe of a mutation
        // compiles, because every mutation that writes that path stages its own copy over it.
        for (String path : BuildStderrLines.pathsCarryingDiagnostics(
                new ArrayList<>(candidates.keySet()), finalOutcome == null ? "" : finalOutcome.stderrTail())) {
            log.info("T2-EZ: not preserving {} — the final build reports a diagnostic located in it", path);
            candidates.remove(path);
        }
        if (candidates.isEmpty()) return Set.of();

        List<String> surviving;
        try {
            surviving = new ArrayList<>(fileService.listAllRelativeFilePathsUnder(outputPath));
        } catch (IOException e) {
            log.warn("T2-EZ: could not scan output tree — preserving nothing this probe: {}", e.getMessage());
            return Set.of();
        }
        // The tree as it will be once the rollback has run: everything created by this probe and
        // NOT preserved is about to be deleted, so it must not count as an existing declaration.
        surviving.removeIf(p -> newlyAddedPaths.contains(p) && !candidates.containsKey(p));
        for (PackageFragmentationCheck.Conflict c : packageFragmentationCheck.findAllAgainst(candidates, surviving)) {
            log.info("T2-EZ: not preserving {} — {} already exists at {}",
                    c.candidatePath(), c.simpleName(), c.existingPath());
            candidates.remove(c.candidatePath());
        }
        return new LinkedHashSet<>(candidates.keySet());
    }

    /**
     * T2-EZ: records both sides of the trade on the run-level ledger — how many injector-created
     * files this probe produced and how many survived. Recording only the second would let the
     * mechanism read as a free win while hiding whether the loop still re-derives what it discards.
     */
    private void notePreservation(List<FixProposal> applied, Set<String> llmStagedPaths,
                                  Set<String> newlyAddedPaths, Set<String> preserved) {
        Set<String> created = new LinkedHashSet<>();
        for (FixProposal proposal : applied) {
            for (FileMutation m : proposal.mutations()) {
                if (m == null || m.path() == null) continue;
                if (llmStagedPaths != null && llmStagedPaths.contains(m.path())) continue;
                if (!newlyAddedPaths.contains(m.path())) continue;
                created.add(m.path());
            }
        }
        if (created.isEmpty()) return;
        compileFixInjector.noteInjectorFileOutcome(created.size(), preserved.size());
        if (preserved.isEmpty()) {
            log.info("T2-EZ: build still red — discarded all {} injector-created file(s); none cleared its "
                    + "own diagnostic or all would fragment the tree", created.size());
        } else {
            log.info("T2-EZ: build still red — preserving {} of {} injector-created file(s) whose own "
                    + "diagnostic cleared: {}", preserved.size(), created.size(), preserved);
        }
    }

    /**
     * T5-N: attempt-level build trace. {@code proposal} is null for the initial probe
     * execution (no fix involved); errorKind then comes from classifying the failing stderr.
     */
    private void emitBuildFixAttempt(String cycleName, String source, int attemptNumber,
                                     FixProposal proposal, BuildOutcome outcome) {
        if (behaviourLogger == null) return;
        String rule = proposal != null ? proposal.record().rule() : null;
        String missingToken = proposal != null ? proposal.record().missingToken() : null;
        List<String> mutatedFiles = proposal != null ? proposal.record().touchedPaths() : List.of();
        String errorKind = null;
        if (proposal != null) {
            errorKind = proposal.record().kind() != null ? proposal.record().kind().name() : null;
        } else if (outcome.result() == BuildResult.COMPILE_ERROR) {
            BuildErrorClassifier.Classification c = BuildErrorClassifier.classify(outcome.stderrTail());
            errorKind = c != null && c.kind() != null ? c.kind().name() : null;
        }
        behaviourLogger.buildFixAttempt(cycleName, source, attemptNumber, rule, errorKind,
                missingToken, mutatedFiles, outcome.result().name(), outcome.durationMs());
    }

    /**
     * T3-BV: a token's diagnostic is gone when no remaining error names the token in a
     * diagnostic-bearing position — a {@code symbol: <kind> <token>} line or a
     * {@code package <token> does not exist} line. Bare substring presence is NOT the test:
     * after a class skeleton lands, every member-access error mentions the class in
     * {@code location:} lines ({@code symbol: method getBookId() location: class Loan}), which
     * proves the class reference RESOLVED — rolling the skeleton back on that observation
     * re-creates the starvation the fix exists for (observed 2026-06-11 22:27: Loan skeleton
     * rolled back although its {@code symbol: class Loan} diagnostic had cleared).
     */
    /**
     * T1-FC: did the fix clear its OWN targeted diagnostic? A token-bearing fix succeeds when its
     * symbol line is gone ({@link #targetedDiagnosticGone(String, String)}). A token-less
     * infrastructure-bootstrap fix (e.g. {@code bootstrap-pom} for {@code MISSING_POM}) succeeds when
     * its error <em>kind</em> is gone from the re-probe — the build staying red for unrelated
     * missing-class reasons does NOT make the bootstrap a failure. One home for the "did this fix
     * resolve its target?" question: the inner-loop chain-progress test and the T2-DY ledger's
     * success/failure recording both call it, so they can no longer disagree (the disagreement was
     * the bootstrap-pom-blacklist wedge — the chain treated a kind-change as progress while the
     * ledger recorded the same re-probe as a failure and blacklisted the bootstrap).
     */
    public static boolean fixTargetCleared(com.walpro.autobuilder.core.build.inject.FixProposal proposal,
                                           String reProbeStderr) {
        if (proposal == null) return false;
        String token = proposal.record().missingToken();
        if (token != null && !token.isBlank()) {
            return targetedDiagnosticGone(reProbeStderr, token);
        }
        // Token-less (config-level) fix: its diagnostic is the error *kind*, not a symbol.
        return BuildErrorClassifier.classify(reProbeStderr == null ? "" : reProbeStderr).kind()
                != proposal.record().kind();
    }

    public static boolean targetedDiagnosticGone(String stderr, String token) {
        if (stderr == null || stderr.isBlank()) return true;
        String quoted = java.util.regex.Pattern.quote(token);
        java.util.regex.Pattern symbolLine = java.util.regex.Pattern.compile(
                "symbol:\\s*(?:class|interface|enum|variable|method|static)?\\s+" + quoted + "\\b");
        java.util.regex.Pattern packageLine = java.util.regex.Pattern.compile(
                "package\\s+" + quoted + "\\s+does not exist");
        return !symbolLine.matcher(stderr).find() && !packageLine.matcher(stderr).find();
    }

    /**
     * T3-BV: distinct-error measure for chain-progress decisions. Prefers the build tool's own
     * total ("N errors" — survives tail-capping because it prints at the end of the output);
     * falls back to counting distinct per-file diagnostic lines, then to 1 for any unparseable
     * failing output (so a no-progress comparison still terminates the chain).
     */
    static int distinctErrorCount(BuildOutcome outcome) {
        if (outcome == null || outcome.result() != BuildResult.COMPILE_ERROR) return 0;
        String stderr = outcome.stderrTail();
        if (stderr == null || stderr.isBlank()) return 1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s+errors?\\b").matcher(stderr);
        int reported = -1;
        while (m.find()) reported = Integer.parseInt(m.group(1));
        if (reported >= 0) return reported;
        long diagnosticLines = stderr.lines()
                .filter(l -> l.matches(".*\\.java:\\[\\d+,\\d+\\].*"))
                .distinct()
                .count();
        return diagnosticLines > 0 ? (int) diagnosticLines : 1;
    }

    /**
     * T1-GE: the files {@code proposal} created (not the LLM's, not pre-existing) that a diagnostic
     * in {@code finalOutcome} is located in. Judged against the chain's FINAL output rather than
     * the re-probe right after the proposal, so a skeleton referencing a type a later pass creates
     * is not charged with a diagnostic that pass then cleared.
     */
    static List<String> createdFilesCarryingDiagnostics(FixProposal proposal, Set<String> llmStagedPaths,
                                                        Set<String> newlyAddedPaths, BuildOutcome finalOutcome) {
        if (proposal == null || finalOutcome == null || finalOutcome.result() != BuildResult.COMPILE_ERROR) {
            return List.of();
        }
        List<String> created = new ArrayList<>();
        for (FileMutation m : proposal.mutations()) {
            if (m == null || m.path() == null) continue;
            if (llmStagedPaths != null && llmStagedPaths.contains(m.path())) continue;
            if (newlyAddedPaths == null || !newlyAddedPaths.contains(m.path())) continue;
            created.add(m.path());
        }
        return BuildStderrLines.pathsCarryingDiagnostics(created, finalOutcome.stderrTail());
    }

    /** T2-DY: records the re-probe outcome on the ledger, swallowing ledger failures. */
    private void recordReProbeSafely(FixProposal proposal, BuildOutcome reProbeOutcome,
                                     String outputPath, CycleContextData context) {
        recordReProbeSafely(proposal, reProbeOutcome, outputPath, context, List.of());
    }

    private void recordReProbeSafely(FixProposal proposal, BuildOutcome reProbeOutcome,
                                     String outputPath, CycleContextData context,
                                     List<String> createdFilesCarryingDiagnostics) {
        try {
            boolean runLevelCapped = compileFixInjector.recordReProbeOutcome(proposal,
                    reProbeOutcome.result(), reProbeOutcome.stderrTail(), outputPath, context.cycleName(),
                    createdFilesCarryingDiagnostics);
            // T2-EN: the same (rule, token) fix has now been re-derived across the cap's worth
            // of cycles without ever landing — hand the recurrence to the T2-EF redirect channel
            // so the planner is told to create the missing type for real, instead of the injector
            // silently re-deriving and discarding the same skeleton every cycle.
            if (runLevelCapped && recurringDefectTracker != null && proposal.record() != null) {
                recurringDefectTracker.noteCappedInjection(
                        proposal.record().missingToken(), context.currentSubGoalId());
            }
        } catch (RuntimeException e) {
            log.debug("T2-DY: ledger recordAttempt failed: {}", e.getMessage());
        }
    }

    /** Restores files to the snapshot captured by {@link #probe}. Used on LLM rejection after a successful compile. */
    public void rollback(MergeRollbackPoint rollbackPoint, String outputPath) {
        if (rollbackPoint == null) return;
        mergeRollbackService.rollback(rollbackPoint, outputPath, fileService);
    }
}
