package com.walpro.autobuilder.core.checkpoint;

import com.walpro.autobuilder.run.CycleContextData;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalTransitionLog;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import com.walpro.autobuilder.run.checkpoint.CheckpointRecord;
/**
 * T4-DQ: returning the loop to a state it was in.
 *
 * <p>The capability, not a harness. Us being able to reproduce a run is a side effect; the point
 * is that a run which has gone down a bad path can back out of it and take a different one. Run
 * {@code 2026-09-01_23-11-25} spent 53 cycles and 25 rollbacks grinding on one compile error and
 * shipped three merges and no controllers; two earlier runs died the same way. A loop that can
 * return to its last good checkpoint and go somewhere else saves those runs.
 *
 * <p>A rewind moves four things, and the fourth is the one that was missing:
 * <ol>
 *   <li><b>the tree</b> — {@code output/} replaced from {@code snapshots/&lt;cycleId&gt;/}, which
 *       the loop has always written every cycle;</li>
 *   <li><b>the goal state</b> — folded back out of the transition log, which is what blocker 1
 *       made possible at all;</li>
 *   <li><b>the cache</b> — restored or cleared, per {@link CacheMode}, and the difference between
 *       those two outcomes is itself a measurement nobody has made;</li>
 *   <li><b>the decision-bearing holders</b> — the brakes, ledgers and streak counters that gate
 *       what the loop is allowed to do next. These never crossed a boundary of any kind before,
 *       and a rewind without them is a rewind that silently keeps deciding as though the undone
 *       cycles had happened.</li>
 * </ol>
 *
 * <p>Refuses rather than half-restores: a checkpoint with no tree snapshot, or whose snapshot has
 * since been cleared, is not rewound to at all. A restore that is subtly wrong is worse than no
 * restore.
 *
 * <p>Owns the mark of a restore under way (meta/restore-in-progress.json). Reads the points under checkpoints/ and
 * their archive. Commands the restore of the tree, the goals and every state holder.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RewindService {

    private final FileService fileService;
    private final ObjectMapper objectMapper;
    private final CheckpointService checkpointService;
    private final StateManifest stateManifest;
    private final GoalTransitionLog goalTransitionLog;
    private final com.walpro.autobuilder.goal.GoalTreeSync goalTreeSync;
    private final StateFingerprintService stateFingerprintService;
    private final com.walpro.autobuilder.platform.RunIdentityService runIdentityService;

    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T6-T: told when the tree on disk is replaced, so no candidate is judged against the old tree's suite. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.build.OperatorSuiteMeasure suiteMeasure;

    @Autowired
    private com.walpro.autobuilder.adapter.KernelArtifactPublisher kernelPublisher;

    /**
     * Return the loop to the state captured at {@code toCycleId}.
     *
     * @param toCycleId the checkpoint to return to
     * @param mode      whether the resolution cache comes back with it
     * @param trigger   what asked for the rewind — a policy id, or {@code "operator"}
     * @param atCycleId the cycle the rewind is being performed in, for the trace
     */
    public Result rewindTo(String toCycleId, CacheMode mode, String trigger, String atCycleId) {
        Prepared prepared = prepare(toCycleId);
        if (prepared.refusal() != null) return Result.refused(toCycleId, prepared.refusal());
        boolean journaled;
        try {
            journaled = kernelPublisher.hasJournal();
        } catch (IOException e) {
            return Result.refused(toCycleId, "could not check publication ownership: " + e.getMessage());
        }
        CheckpointRecord record = prepared.record();
        String treeSource = prepared.treeSource();
        GoalTransitionLog.Fold fold = prepared.fold();
        CheckpointService.CarriedContext carried = prepared.carried();
        List<String> failures = new ArrayList<>();

        // T4-KO: a journaled restore is several writes -- files, journal goals, planner, holders -- so it is marked
        // first; a restore interrupted between them is finished at the next tick (see interruptedRestore()).
        if (journaled && !markRestore(new InterruptedRestore(toCycleId, mode, trigger), failures)) {
            return Result.refused(toCycleId, "the restore could not be marked as begun: " + failures);
        }
        boolean treeRestored = journaled ? publishTree(record, treeSource, failures) : restoreTree(treeSource, failures);
        if (!treeRestored) {
            // A publication that failed was rolled back, so nothing of the restore happened.
            if (journaled) clearRestoreMark();
            return Result.refused(toCycleId, "the tree could not be restored: " + failures);
        }

        int undone = fold.transitionsUndone();
        com.walpro.autobuilder.goal.GoalTreeSync.RewindResult goals;
        try {
            goals = journaled
                    ? goalTreeSync.restoreGoalStateAt(record.journalRevision(), toCycleId,
                            fold.statuses(), fold.existingGoalIds(), record.currentSubGoalId(), record.rootGoalId())
                    : goalTreeSync.restoreGoalStateAsOf(
                            fold.statuses(), fold.existingGoalIds(), record.currentSubGoalId(), record.rootGoalId());
        } catch (Exception e) {
            failures.add("goal state: " + e.getMessage());
            goals = new com.walpro.autobuilder.goal.GoalTreeSync.RewindResult(0, 0, record.currentSubGoalId());
        }

        StateManifest.Restore holders =
                stateManifest.restore(checkpointService.holdersNode(record), objectMapper);
        failures.addAll(holders.failures());

        applyCacheMode(record, mode, failures, treeSource);

        // The carried context: what the next tick reads, and the one part of the state that is
        // neither a holder nor a goal. A point taken before contexts were captured has none, and the
        // caller settles from the context of the cycle just backed out of -- reported here, because
        // every consecutive-cycle counter then restarts and the prompt describes a tree that is no
        // longer there. A supplied context (see CheckpointArchive#CONTEXT_PROVENANCE_FILE) is relayed
        // with its provenance so the rewind never reads as a capture of something nobody captured.
        if (!carried.present()) {
            failures.add("carried cycle context was not captured by this point — the next cycle "
                    + "carries forward from the context of the cycle just backed out of");
        } else if (carried.provenance() != null) {
            failures.add("carried cycle context is not a capture: " + carried.provenance());
        }

        // T4-DQ decision 4: the completeness check, run at the restore rather than asserted at
        // design time. Anything the checkpoint failed to capture, and that actually matters, shows
        // up here as a named diverging component — and the caller is told, rather than continuing
        // on a state that only looks restored.
        List<String> divergences = verifyRestoredState(record, carried.context(), goals.rewoundOutIds());
        for (String component : divergences) {
            failures.add("state diverged after restore: " + component);
        }

        // The loop's state is now that of the target, whatever the checkpoint listing says is newest.
        checkpointService.notePositionAfterRewind(toCycleId, atCycleId);
        if (suiteMeasure != null) suiteMeasure.treeReplaced();
        if (journaled) clearRestoreMark();

        Result result = new Result(true, toCycleId, null, mode, holders.restored().size(),
                holders.reset().size(), goals.statusesRestored(), goals.goalsRewoundOut(), undone,
                true, List.copyOf(failures), carried.context(), carried.source());

        log.warn("T4-DQ: REWOUND to {} (trigger={}, cache={}) — holders restored={} reset={}, "
                        + "goal statuses restored={}, goals rewound out={}, goal transitions undone={}, "
                        + "carried context={}{}",
                toCycleId, trigger, mode, result.holdersRestored(), result.holdersReset(),
                result.goalStatusesRestored(), result.goalsRewoundOut(), undone, carried.source(),
                failures.isEmpty() ? "" : ", failures=" + failures);
        if (behaviourLogger != null) {
            behaviourLogger.rewindPerformed(atCycleId, toCycleId, trigger, mode.name(),
                    result.holdersRestored(), result.holdersReset(), result.goalStatusesRestored(),
                    undone, true, carried.source(), result.failures());
        }
        return result;
    }

    /** T4-KO: where a journaled restore is marked while it runs, relative to {@code file.base-path}. */
    public static final String RESTORE_MARK = "meta/restore-in-progress.json";

    /** T4-KO: a journaled restore that began and has not finished: the point, the cache mode and who asked. */
    public record InterruptedRestore(String toCycleId, CacheMode mode, String trigger) {}

    /**
     * T4-KO: the journaled restore that began and did not finish -- the JVM stopped between its writes. Restoring
     * to the same point again finishes it: each step leaves alone what already holds. Empty when none is pending.
     */
    public Optional<InterruptedRestore> interruptedRestore() {
        try {
            if (!fileService.exists(RESTORE_MARK)) return Optional.empty();
            return Optional.of(objectMapper.readValue(fileService.readString(RESTORE_MARK), InterruptedRestore.class));
        } catch (IOException | RuntimeException e) {
            log.warn("T4-KO: the restore mark is unreadable ({}) -- leaving it for a person to look at", e.getMessage());
            return Optional.empty();
        }
    }

    /** T4-KO: drops the mark of an interrupted restore that cannot be finished. */
    public void abandonInterruptedRestore() {
        clearRestoreMark();
    }

    private boolean markRestore(InterruptedRestore restore, List<String> failures) {
        try {
            fileService.writeJson(RESTORE_MARK, restore);
            return true;
        } catch (IOException | RuntimeException e) {
            failures.add("mark: " + e.getMessage());
            return false;
        }
    }

    private void clearRestoreMark() {
        try {
            fileService.deleteFile(RESTORE_MARK);
        } catch (IOException | RuntimeException e) {
            log.warn("T4-KO: the restore finished but its mark could not be removed: {}", e.getMessage());
        }
    }

    /** What a restore needs, all of it found before anything is written; or why the point cannot be restored. */
    private record Prepared(String refusal, CheckpointRecord record, String treeSource, GoalTransitionLog.Fold fold,
                            CheckpointService.CarriedContext carried) {
        static Prepared refused(String why) {
            return new Prepared(why, null, null, null, null);
        }
    }

    /**
     * T4-KO: check that the point is this project's own and that everything it restores is there -- its files, its
     * goal history, the loop's captured state and the context the next tick reads -- and, once the project has a
     * journal, that its files are the ones the journal had published at the revision the point names. Nothing is
     * written here: a point that fails any of it is refused before the live tree is touched.
     */
    private Prepared prepare(String toCycleId) {
        Optional<CheckpointRecord> found = checkpointService.readAnyRun(toCycleId);
        if (found.isEmpty()) return Prepared.refused("no checkpoint for that cycle");
        CheckpointRecord record = found.get();
        String lineage = runIdentityService.lineageId();
        if (!java.util.Objects.equals(record.lineageId(), lineage)) {
            return Prepared.refused("this point belongs to another project (lineage " + record.lineageId()
                    + "); only this project's own points can be restored");
        }
        if (!record.restorable()) return Prepared.refused("checkpoint has no tree snapshot to restore");
        // The run's own snapshot when it survives, the archived source-only copy otherwise. The
        // second is what lets a rewind reach a point from an earlier run, whose snapshots/ was
        // cleared at that run's boundary by design.
        String treeSource = checkpointService.treeStillPresent(record)
                ? record.snapshotPath()
                : checkpointService.archivePathOf(toCycleId).orElse(null);
        if (treeSource == null) {
            return Prepared.refused("neither the checkpoint's tree snapshot nor an archived copy is on disk");
        }
        if (!record.complete()) {
            // A holder that refused capture would come back as its start-of-run value, not the value
            // it had: a restore that silently changes a decision.
            return Prepared.refused("the checkpoint is incomplete -- these parts of the loop's state were not "
                    + "captured: " + record.captureFailures());
        }

        // One read of the log for all three views — statuses, existence and how much is undone —
        // so a rewind cannot restore a goal it also believes never existed.
        GoalTransitionLog.Fold fold = goalTransitionLog.foldAtForLineage(record.goalTransitionSeq(),
                record.lineageId(), record.at() != null ? record.at().toString() : null);
        if (!fold.historyAvailable() || (record.goalTransitionSeq() > 0 && fold.statuses().isEmpty())) {
            // A point taken after goal history existed, folding to nothing, means the history is
            // gone: its tree could be restored but its goals could not, and a tree without its goals
            // is not a state to continue from.
            return Prepared.refused("the goal history this point needs is not on record (fold at seq "
                    + record.goalTransitionSeq() + ")");
        }

        CheckpointService.CarriedContext carried = checkpointService.readCarriedContext(toCycleId, treeSource);
        boolean contextWasRecorded = record.fingerprint() != null && record.fingerprint().context() != null;
        if (!carried.present() && contextWasRecorded) {
            // Different from never having captured one: the checkpoint's own fingerprint says it
            // had a context, and it is not there now. That is a loss, not an old point.
            return Prepared.refused("carried cycle context is MISSING — this checkpoint recorded one, and "
                    + "neither its own copy nor the archived copy is on disk");
        }

        String unbound = journalMismatch(record, treeSource);
        if (unbound != null) return Prepared.refused(unbound);
        return new Prepared(null, record, treeSource, fold, carried);
    }

    /**
     * T4-KO: null when the point's files are the ones the project journal had published at the revision the point
     * names, or when the project has no journal to bind to; otherwise what is wrong. Reads only.
     */
    private String journalMismatch(CheckpointRecord record, String treeSource) {
        try {
            Long live = kernelPublisher.committedRevision();
            if (live == null) return null;
            Long revision = record.journalRevision();
            if (revision == null) {
                return "the point names no journal revision (it was taken before checkpoints recorded one), so its "
                        + "files cannot be checked against the project journal";
            }
            if (revision > live) {
                return "the point names journal revision " + revision + ", beyond the " + live
                        + " the project journal has committed";
            }
            Map<String, String> published = kernelPublisher.publishedInputsAt(revision);
            Map<String, String> tree = new java.util.TreeMap<>(kernelPublisher.treeInputs(fileService.resolveSecurePath(treeSource)));
            tree.keySet().removeIf(path -> path.equals(MutationSnapshotService.SNAPSHOT_STATE_FILE)
                    || path.startsWith(CheckpointArchive.RESERVED_PREFIX));
            if (published.equals(tree)) return null;
            java.util.TreeSet<String> paths = new java.util.TreeSet<>(published.keySet());
            paths.addAll(tree.keySet());
            List<String> differing = paths.stream()
                    .filter(path -> !java.util.Objects.equals(published.get(path), tree.get(path)))
                    .limit(5).toList();
            return "the point's files are not the ones the project journal had published at revision " + revision
                    + " (differing: " + differing + ")";
        } catch (IOException | RuntimeException e) {
            return "the point could not be checked against the project journal: " + e.getMessage();
        }
    }

    /**
     * Recompute the fingerprint and name every component that does not match what the checkpoint
     * recorded. The cache is deliberately outside the fingerprint: FRESH mode clears it ON PURPOSE,
     * so a mode difference is not a divergence.
     */
    private List<String> verifyRestoredState(CheckpointRecord record, CycleContextData restoredContext,
                                             java.util.Set<String> rewoundOut) {
        if (record.fingerprint() == null) {
            // Not silence: a rewind nobody could check is a different thing from a clean one.
            return List.of("not verified — this checkpoint carries no readable fingerprint");
        }
        try {
            // T4-KO: a goal the restore rewound out is kept by the journal as retired, but the point never had it.
            return stateFingerprintService.current(restoredContext, rewoundOut).divergencesFrom(record.fingerprint());
        } catch (Exception e) {
            return List.of("fingerprint could not be recomputed: " + e.getMessage());
        }
    }

    /**
     * The points an OPERATOR could return to right now, newest first: this project's own, from this run and earlier
     * ones, whose tree is still on disk or in the archive.
     *
     * <p>Deliberately wider than what the loop may choose on its own — see
     * {@link CheckpointService#autoRewindCandidates()}. Reaching back across a run is a person's call.
     */
    public List<CheckpointRecord> available() {
        return checkpointService.allRestorablePoints(CheckpointService.ACROSS_RUN_LIMIT);
    }

    /**
     * The newest checkpoint strictly older than {@code beforeCycleId} that an automatic rewind may
     * target, or empty. What a policy asks for when it wants "back up one point" without naming
     * one. See {@link CheckpointService#autoRewindCandidates()} for what that excludes.
     */
    public Optional<CheckpointRecord> lastGoodBefore(String beforeCycleId) {
        for (CheckpointRecord record : checkpointService.autoRewindCandidates()) {
            if (beforeCycleId == null || record.cycleId().compareTo(beforeCycleId) < 0) {
                return Optional.of(record);
            }
        }
        return Optional.empty();
    }

    /**
     * The newest checkpoint strictly older than {@code beforeCycleId} whose cycle LANDED WORK, out
     * of those an automatic rewind may target — the last point at which the run was still merging
     * AND still had something to merge toward. Both halves were learned in the field: see
     * {@link CheckpointService#autoRewindCandidates()}, where dropping either one sent a stalled
     * run onto a finished earlier one.
     */
    public Optional<CheckpointRecord> lastMergedBefore(String beforeCycleId) {
        return lastMergedBefore(beforeCycleId, null);
    }

    /**
     * T6-T: the operator's suite on the tree on disk now. The gate's own measure when it has one; right
     * after a rewind -- before the suite has run on the restored tree -- the measure recorded at the point
     * returned to, since that tree is the one on disk. Null when neither is known.
     */
    public com.walpro.autobuilder.run.build.TreeTestMeasure treeMeasureNow() {
        if (suiteMeasure == null) return null;
        com.walpro.autobuilder.run.build.TreeTestMeasure live = suiteMeasure.ofTree();
        if (live != null) return live;
        return checkpointService.position()
                .filter(CheckpointService.Position::rewound)
                .flatMap(p -> checkpointService.read(p.cycleId()))
                .map(CheckpointRecord::treeTests)
                .orElse(null);
    }

    /** T6-T: as above, among the points no worse on the operator's suite than {@code currentTree}. */
    public Optional<CheckpointRecord> lastMergedBefore(String beforeCycleId,
                                                       com.walpro.autobuilder.run.build.TreeTestMeasure currentTree) {
        for (CheckpointRecord record : checkpointService.autoRewindCandidates()) {
            if (!record.merged()) continue;
            if (!com.walpro.autobuilder.run.build.TreeTestMeasure.admissible(record.treeTests(), currentTree)) continue;
            if (beforeCycleId == null || record.cycleId().compareTo(beforeCycleId) < 0) {
                return Optional.of(record);
            }
        }
        return Optional.empty();
    }

    /**
     * Replace {@code output/} with the checkpoint's tree — staged, then swapped.
     *
     * <p>This is the one destructive step in a rewind, and it operates on the only copy of the
     * artifact the run is building. A delete-then-copy that fails halfway leaves no tree at all,
     * which turns a recoverable bad path into a dead run — the exact outcome the capability exists
     * to prevent. So the snapshot is assembled into a staging directory first and the live tree is
     * only removed once there is a complete replacement to put in its place.
     */
    private boolean restoreTree(String treeSource, List<String> failures) {
        Path staged = stageTree(treeSource, failures);
        if (staged == null) return false;
        try {
            Path output = fileService.resolveSecurePath("output");
            if (Files.exists(output)) deleteRecursive(output);
            Files.move(staged, output);
            return true;
        } catch (IOException | RuntimeException e) {
            failures.add("tree: " + e.getMessage());
            clearStaging();
            return false;
        }
    }

    /**
     * T4-KO: put the checkpoint's files back through the project journal -- one fenced publication of the staged
     * copy, so the history stays and an interrupted one is rolled back on reopen. True when the live tree holds them.
     */
    private boolean publishTree(CheckpointRecord record, String treeSource, List<String> failures) {
        Path staged = stageTree(treeSource, failures);
        if (staged == null) return false;
        try {
            kernelPublisher.publishRestore(fileService.resolveSecurePath("output"), staged, record.journalRevision());
            return true;
        } catch (IOException | RuntimeException e) {
            failures.add("tree: " + e.getMessage());
            return false;
        } finally {
            clearStaging();
        }
    }

    private static final String STAGING = "output.rewind-staging";

    /** The checkpoint's tree copied beside {@code output/}, with everything that is not project source removed. */
    private Path stageTree(String treeSource, List<String> failures) {
        try {
            Path stagingPath = fileService.resolveSecurePath(STAGING);
            if (Files.exists(stagingPath)) deleteRecursive(stagingPath);
            fileService.ensureFolderExists(STAGING);
            fileService.copyFolder(treeSource, STAGING);
            // The snapshot directory carries T4-CA's state stamp, which belongs to the snapshot
            // rather than to the project — restoring it would plant a stray file in the tree the
            // loop then reads back as source.
            fileService.deleteFile(STAGING + "/" + MutationSnapshotService.SNAPSHOT_STATE_FILE);
            // An archived point keeps its cache alongside the tree; it is state, not source, and
            // must not be planted into output/ where the loop would read it back as project files.
            fileService.deleteRecursively(STAGING + "/" + CheckpointArchive.CACHE_SUBDIR);
            // Likewise everything else the archive keeps beside the tree under its reserved prefix
            // — the carried context, its provenance note, and whatever a later build adds. Named
            // deletes were the first version, and the first field rewind planted a third file a
            // person had put there into output/, where the loop read it back as source.
            stripReservedEntries(stagingPath);

            if (isEmptyTree(stagingPath)) {
                failures.add("tree: the checkpoint's snapshot staged empty — refusing to replace a "
                        + "live tree with nothing");
                clearStaging();
                return null;
            }
            return stagingPath;
        } catch (IOException | RuntimeException e) {
            failures.add("tree: " + e.getMessage());
            clearStaging();
            return null;
        }
    }

    private void clearStaging() {
        try {
            Path stagingPath = fileService.resolveSecurePath(STAGING);
            if (Files.exists(stagingPath)) deleteRecursive(stagingPath);
        } catch (IOException | RuntimeException cleanup) {
            log.debug("T4-DQ: could not clear the rewind staging directory: {}", cleanup.getMessage());
        }
    }

    /** Remove every top-level entry of the staged tree that carries the archive's reserved prefix. */
    private void stripReservedEntries(Path stagingPath) throws IOException {
        try (Stream<Path> entries = Files.list(stagingPath)) {
            for (Path entry : entries.filter(p -> p.getFileName().toString()
                    .startsWith(CheckpointArchive.RESERVED_PREFIX)).toList()) {
                if (Files.isDirectory(entry)) deleteRecursive(entry); else Files.deleteIfExists(entry);
            }
        }
    }

    private boolean isEmptyTree(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.noneMatch(Files::isRegularFile);
        }
    }

    /**
     * FAITHFUL restores the cache copy taken with the checkpoint; FRESH clears it. Running the
     * same rewind both ways and comparing what the loop then does is how we find out whether the
     * cache is a pure optimisation or is quietly steering decisions — which nobody knows today.
     */
    private void applyCacheMode(CheckpointRecord record, CacheMode mode, List<String> failures,
                                String treeSource) {
        try {
            Path cache = fileService.resolveSecurePath(CheckpointService.CACHE_DIR);
            if (Files.exists(cache)) deleteRecursive(cache);
            fileService.ensureFolderExists(CheckpointService.CACHE_DIR);
            if (mode == CacheMode.FAITHFUL) {
                // The checkpoint's own copy when this run took it; the archived copy when the point
                // belongs to an earlier run, whose checkpoints/ went at that run's boundary.
                String copy = checkpointService.cacheCopyPath(record.cycleId());
                boolean fromCheckpoint = record.cacheCaptured() && fileService.exists(copy);
                String archived = treeSource + "/" + CheckpointArchive.CACHE_SUBDIR;
                if (fromCheckpoint) {
                    fileService.copyFolder(copy, CheckpointService.CACHE_DIR);
                } else if (fileService.exists(archived)) {
                    fileService.copyFolder(archived, CheckpointService.CACHE_DIR);
                } else {
                    failures.add("cache: FAITHFUL requested but no cache copy was kept for this point");
                }
            }
        } catch (IOException | RuntimeException e) {
            failures.add("cache: " + e.getMessage());
        }
    }

    private void deleteRecursive(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new RuntimeException("Failed to delete: " + p, e);
                }
            });
        }
    }

    /**
     * What a rewind did, or why it did not happen. A refusal is a first-class outcome: the caller
     * must be able to tell "returned to that state" from "could not, carry on forward".
     */
    public record Result(boolean performed,
                         String toCycleId,
                         String refusedBecause,
                         CacheMode cacheMode,
                         int holdersRestored,
                         int holdersReset,
                         int goalStatusesRestored,
                         int goalsRewoundOut,
                         int goalTransitionsUndone,
                         boolean treeRestored,
                         List<String> failures,
                         /** The context the caller settles the loop from; null when the point carries none. */
                         CycleContextData carriedContext,
                         /** {@code checkpoint}, {@code archive} or {@code none} — see {@link CheckpointService.CarriedContext}. */
                         String carriedContextSource) {

        static Result refused(String toCycleId, String why) {
            return new Result(false, toCycleId, why, null, 0, 0, 0, 0, 0, false, List.of(), null, "none");
        }

        public Optional<CycleContextData> carried() {
            return Optional.ofNullable(carriedContext);
        }

        /** True when the rewind happened and nothing inside it reported a problem. */
        public boolean clean() {
            return performed && (failures == null || failures.isEmpty());
        }
    }
}
