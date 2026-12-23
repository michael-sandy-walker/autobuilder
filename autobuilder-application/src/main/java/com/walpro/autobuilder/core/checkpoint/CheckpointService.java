package com.walpro.autobuilder.core.checkpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalTransitionLog;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.walpro.autobuilder.run.checkpoint.CheckpointRecord;
/**
 * T4-DQ slice 1: writes the points the loop can return to.
 *
 * <p>A checkpoint is mostly references. The output tree is already copied to
 * {@code snapshots/<cycleId>/} every cycle and the cycle context is already serialised whole to
 * {@code mutations/<cycleId>/meta.json}, so what this adds is the part that was never captured
 * anywhere: the decision-bearing in-memory holders, the fold cut point in the goal-status history,
 * and — for the FAITHFUL cache mode — a copy of {@code cache/}, which is a few kilobytes.
 *
 * <p>Cadence is every cycle by default, matching the tree snapshot that a checkpoint is useless
 * without. Storage is bounded by {@link #retainCheckpoints}: the JSON is small, but an unbounded
 * per-cycle directory is how the snapshot tree got to hundreds of megabytes.
 *
 * <p>Owns the points under checkpoints/, the position the loop stands at. Reads the output tree, the goal
 * transitions, every state holder. Commands nothing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CheckpointService {

    public static final String CHECKPOINTS_DIR = "checkpoints";

    /**
     * How far back the cross-run index is read. One number, used by every caller that asks for
     * points beyond this run, so the operator listing and an enabled cross-run rewind see the
     * same history rather than two different depths of it.
     */
    public static final int ACROSS_RUN_LIMIT = 500;
    public static final String CHECKPOINT_FILE = "checkpoint.json";
    public static final String CACHE_DIR = "cache";

    /**
     * The carried cycle context as it stood when the point was taken — the object the scheduler
     * hands to the next tick. Written beside the record rather than referenced via
     * {@code mutations/<cycleId>/meta.json}: that file is written MID-cycle (after evolution,
     * before evaluation, so it carries the previous cycle's verdict, not this one's) and is
     * cleared at the run boundary. Neither property makes it something a rewind can settle from.
     */
    public static final String CONTEXT_FILE = "context.json";

    private final FileService fileService;
    private final ObjectMapper objectMapper;
    private final StateManifest stateManifest;
    private final GoalTransitionLog goalTransitionLog;
    private final RunIdentityService runIdentityService;
    private final StateFingerprintService stateFingerprintService;
    private final com.walpro.autobuilder.goal.GoalTree goalTree;
    private final CheckpointArchive checkpointArchive;

    /**
     * T4-DQ: the cross-run index. Optional so a context without a graph keeps exactly the
     * within-run behaviour it had; with one, a point outlives the run that took it.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.graph.checkpoint.CheckpointGraphService checkpointGraphService;

    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T6-T: the operator's suite on the merged tree, recorded with each merged point (see TreeTestMeasure). */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.build.OperatorSuiteMeasure suiteMeasure;

    /** T4-KO: the project journal, whose committed revision each point is bound to. */
    @Autowired
    private com.walpro.autobuilder.adapter.KernelArtifactPublisher kernelPublisher;

    /** Off by default is the wrong default for a safety net; on by default, one switch to disable. */
    @Value("${autobuilder.checkpoint.enabled:true}")
    private boolean enabled = true;

    /** How many checkpoint directories to keep. Older ones are pruned oldest-first. */
    @Value("${autobuilder.checkpoint.retain:40}")
    private int retainCheckpoints = 40;

    /**
     * Whether an AUTOMATIC rewind may leave the run it is in. Off: the loop backs out only to
     * points its own run took, and reaching into an earlier run of the lineage stays something a
     * person asks for by hand. See {@link #autoRewindCandidates()} for why that is the default.
     *
     * <p>Governs the policy alone. The operator listing is deliberately unaffected.
     */
    @Setter
    @Value("${autobuilder.rewind.auto-cross-run-enabled:false}")
    private boolean autoCrossRunEnabled = false;

    /**
     * T4-DQ: which point the loop's state currently IS. Advances to every checkpoint as it is
     * written and jumps back on a rewind, so a reader can tell "the newest point on disk" apart
     * from "where the loop stands" — after a rewind those differ, and nothing else records the
     * difference (the status endpoint keeps naming the last cycle that RAN). In memory only: a
     * fresh JVM has no position until its first checkpoint, and readers fall back to the newest
     * point, which is then also correct.
     *
     * @param cycleId     the checkpoint the loop's state corresponds to
     * @param since       when it got there
     * @param rewound     true when it got there by a rewind rather than by finishing that cycle
     * @param fromCycleId for a rewind, the cycle the loop was at before; otherwise null
     */
    public record Position(String cycleId, java.time.Instant since, boolean rewound, String fromCycleId) {}

    private volatile Position position;

    /**
     * T4-EG: the position, kept beside the points so it outlives the JVM. Continue returns to it: after a rewind the
     * loop stands at an older point than the newest on disk, and continuing from the newest would undo the rewind.
     */
    static final String POSITION_FILE = CHECKPOINTS_DIR + "/position.json";

    /** T4-EG: where a point outside a cycle gets its tree copy. Optional so a context without one writes cycle points only. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.build.MutationSnapshotService snapshotService;

    public Optional<Position> position() {
        return Optional.ofNullable(position);
    }

    /** Called by the rewind once its restore succeeded: the loop's state is now that of {@code toCycleId}. */
    public void notePositionAfterRewind(String toCycleId, String fromCycleId) {
        setPosition(new Position(toCycleId, java.time.Instant.now(), true, fromCycleId));
    }

    private void setPosition(Position p) {
        position = p;
        try {
            fileService.writeJson(POSITION_FILE, p);
        } catch (IOException | RuntimeException e) {
            log.warn("T4-EG: the position {} was not written -- a continue would return to the newest point: {}",
                    p.cycleId(), e.getMessage());
        }
    }

    /**
     * T4-EG: the point the project stands at -- the position as last written, by this JVM or an earlier one, or the
     * newest point when none was. Empty when there is nothing to return to.
     */
    public Optional<CheckpointRecord> standing() {
        try {
            if (fileService.exists(POSITION_FILE)) {
                Position p = objectMapper.readValue(fileService.readString(POSITION_FILE), Position.class);
                Optional<CheckpointRecord> at = read(p.cycleId()).filter(CheckpointRecord::restorable)
                        .filter(this::treeStillPresent);
                if (at.isPresent()) return at;
                log.warn("T4-EG: the position {} has no restorable point on disk -- standing at the newest one", p.cycleId());
            }
        } catch (IOException | RuntimeException e) {
            log.warn("T4-EG: the position is unreadable ({}) -- standing at the newest point", e.getMessage());
        }
        return restorableCheckpoints().stream().findFirst();
    }

    /**
     * T4-EG: a point where the state changed outside a cycle -- the loop halted, an input came in or was decided -- so
     * the project can be continued from exactly there. {@code carried} is the context the next tick reads, kept as it
     * is; with none (nothing ran in this JVM), the standing point's. The tree is copied as it is now, under the point's
     * own id, which sorts after every cycle before it.
     */
    public Optional<CheckpointRecord> writePoint(CycleContextData carried, String why) {
        if (!enabled || snapshotService == null) return Optional.empty();
        try {
            CycleContextData base = carried;
            if (base == null) {
                base = standing().map(r -> readCarriedContext(r.cycleId(), null).context()).orElse(null);
            }
            if (base == null) base = CycleContextData.builder().build();
            String id = nextPointId();
            CycleContextData copy = snapshotService.writeSnapshot(base.withCycleName(id).withMerged(false)
                    .withOutputPath(fileService.resolveSecurePath("output").toString()));
            Optional<CheckpointRecord> written = writeRecord(base, id, copy.snapshotPath(), false);
            written.ifPresent(r -> log.info("T4-EG: point {} written outside a cycle -- {}", id, why));
            return written;
        } catch (IOException | RuntimeException e) {
            log.warn("T4-EG: the point for '{}' was not written: {}", why, e.getMessage());
            return Optional.empty();
        }
    }

    private String nextPointId() {
        long now = java.time.Instant.now().toEpochMilli();
        List<String> cycles = listCheckpointCycles();
        if (!cycles.isEmpty()) {
            String last = cycles.get(cycles.size() - 1);
            try {
                now = Math.max(now, Long.parseLong(last.substring(last.indexOf('-') + 1)) + 1);
            } catch (NumberFormatException ignored) {
                // a point not named by its time: the clock alone orders this one
            }
        }
        return "cycle-" + now;
    }

    /**
     * Take a checkpoint at the end of {@code context}'s cycle. Never throws: a failed checkpoint
     * costs the loop the ability to rewind to this point, which must not also cost it the cycle.
     */
    public Optional<CheckpointRecord> write(CycleContextData context) {
        if (!enabled || context == null || context.cycleName() == null) return Optional.empty();
        return writeRecord(context, context.cycleName(), context.snapshotPath(), context.merged());
    }

    /** The point {@code id}: the holders now, {@code context} as the carried context, {@code snapshotPath} as its tree. */
    private Optional<CheckpointRecord> writeRecord(CycleContextData context, String id, String snapshotPath, boolean merged) {
        try {
            String dir = CHECKPOINTS_DIR + "/" + id;
            fileService.ensureFolderExists(dir);

            StateManifest.Capture capture = stateManifest.capture();
            boolean cacheCopied = copyCache(dir);

            CheckpointRecord record = new CheckpointRecord(
                    id,
                    java.time.Instant.now(),
                    runIdentityService.runId(),
                    runIdentityService.lineageId(),
                    context.currentGoalId(),
                    // T4-DQ: the PLANNER's pointer, not the cycle context's. They are two copies
                    // of one fact and the context's is taken earlier in the cycle, so recording it
                    // here while the fingerprint digests the planner's made every rewind restore a
                    // pointer that had never been fingerprinted — reported, correctly, as a goal
                    // divergence on the first two field rewinds.
                    goalTree.getCurrentSubGoalId(),
                    goalTransitionLog.currentSeq(),
                    snapshotPath,
                    context.mutationPath() == null ? null : context.mutationPath() + "/meta.json",
                    merged,
                    cacheCopied,
                    capture.state(),
                    capture.failures(),
                    // The context goes into the fingerprint too, so a checkpoint that captured
                    // one makes a claim a later restore can check.
                    stateFingerprintService.of(capture, context),
                    // T6-T: only at a merge -- an unmerged cycle can leave injected writes on disk that
                    // no suite run has seen, and only merged points are rewound to anyway.
                    merged && suiteMeasure != null ? suiteMeasure.ofTree() : null,
                    CheckpointRecord.FORMAT_VERSION,
                    // T4-KO: read after the tree snapshot, so the point names the journal state its tree came from;
                    // a restore checks the two against each other before it writes anything.
                    kernelPublisher.committedRevision());

            fileService.writeJson(dir + "/" + CHECKPOINT_FILE, record);
            setPosition(new Position(record.cycleId(), record.at(), false, null));

            // The carried context is not a holder — it is the record of the cycle that just ran,
            // and the one thing the restore cannot rebuild from holders and goals. Without it a
            // rewind settles from the context of the path being backed out of: its streaks,
            // relayed rejection reasons and build observations describe a tree that is no longer
            // there, and every consecutive-cycle counter restarts from zero.
            String contextPath = dir + "/" + CONTEXT_FILE;
            try {
                fileService.writeJson(contextPath, context);
            } catch (IOException | RuntimeException e) {
                contextPath = null;
                log.warn("T4-DQ: checkpoint {} could not capture the carried context: {}",
                        record.cycleId(), e.getMessage());
            }

            // Keep the point reachable after this run ends: a source-only tree copy that reset and
            // resume do not clear, and an index entry in the graph, which they do not purge either.
            String archivePath = checkpointArchive.archive(record.cycleId(), record.snapshotPath(), contextPath);
            if (checkpointGraphService != null) {
                checkpointGraphService.record(record, archivePath);
            }
            prune();

            if (!capture.complete()) {
                log.warn("T4-DQ: checkpoint {} is INCOMPLETE — holders that refused capture: {}",
                        record.cycleId(), capture.failures());
            }
            log.debug("T4-DQ: checkpoint written for {} (holders={}, goalSeq={}, tree={})",
                    record.cycleId(), record.holders().size(), record.goalTransitionSeq(), record.snapshotPath());
            if (behaviourLogger != null) {
                behaviourLogger.checkpointWritten(record.cycleId(), record.holders().size(),
                        record.goalTransitionSeq(), record.restorable(), capture.failures().size());
            }
            return Optional.of(record);
        } catch (Exception e) {
            log.warn("T4-DQ: checkpoint for cycle {} failed: {}", id, e.getMessage());
            // Leave no directory that looks like a point and holds none — the listing would offer
            // it and every read of it would fail.
            try {
                fileService.deleteRecursively(CHECKPOINTS_DIR + "/" + id);
            } catch (IOException | RuntimeException cleanup) {
                log.debug("T4-DQ: could not clear the failed checkpoint directory for {}: {}",
                        id, cleanup.getMessage());
            }
            return Optional.empty();
        }
    }

    /**
     * Read a checkpoint back, or empty when there is none for that cycle.
     *
     * <p><b>The fingerprint is a check, not the payload, and is dropped rather than allowed to
     * cost the restore.</b> Learned the hard way: changing the fingerprint's shape made every
     * checkpoint on disk unreadable, so a run's ten perfectly restorable points — full trees, all
     * holders, no capture failures — became unreachable because the VERIFICATION had changed. A
     * checkpoint that can be restored but not verified is worth strictly more than one that can be
     * neither, and it says which it is: {@code fingerprint == null} means the round trip goes
     * unchecked, which the rewind reports rather than hides.
     */
    public Optional<CheckpointRecord> read(String cycleId) {
        if (cycleId == null || cycleId.isBlank()) return Optional.empty();
        String path = CHECKPOINTS_DIR + "/" + cycleId + "/" + CHECKPOINT_FILE;
        String json;
        try {
            if (!fileService.exists(path)) return Optional.empty();
            json = fileService.readString(path);
        } catch (IOException | RuntimeException e) {
            log.warn("T4-DQ: checkpoint {} is unreadable: {}", cycleId, e.getMessage());
            return Optional.empty();
        }
        // T4-MJ: a checkpoint a newer build wrote is not restorable here; said, not guessed at.
        Integer version = null;
        try {
            JsonNode declared = objectMapper.readTree(json).get(com.walpro.autobuilder.persistence.StoredFormat.FIELD);
            if (declared != null && !declared.isNull()) version = declared.asInt();
        } catch (Exception ignored) {
            // an unparseable file is reported as unreadable below
        }
        try {
            com.walpro.autobuilder.persistence.StoredFormat.requireReadable(path, version, CheckpointRecord.FORMAT_VERSION);
        } catch (com.walpro.autobuilder.persistence.StoredFormat.NewerFormatException e) {
            log.warn("T4-MJ: checkpoint {} is not restorable by this build: {}", cycleId, e.getMessage());
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(json, CheckpointRecord.class));
        } catch (Exception first) {
            try {
                com.fasterxml.jackson.databind.JsonNode tree = objectMapper.readTree(json);
                if (tree instanceof com.fasterxml.jackson.databind.node.ObjectNode object
                        && object.has("fingerprint")) {
                    object.remove("fingerprint");
                    CheckpointRecord record = objectMapper.treeToValue(object, CheckpointRecord.class);
                    log.info("T4-DQ: checkpoint {} carries a fingerprint this build cannot read — "
                            + "keeping the point, restoring it unverified ({}).", cycleId, first.getMessage());
                    return Optional.of(record);
                }
            } catch (Exception ignored) {
                // fall through to the original failure
            }
            log.warn("T4-DQ: checkpoint {} is unreadable: {}", cycleId, first.getMessage());
            return Optional.empty();
        }
    }

    /** Captured state as a tree, for a restore that wants the raw node. */
    public JsonNode holdersNode(CheckpointRecord record) {
        return objectMapper.valueToTree(record.holders());
    }

    /**
     * The carried cycle context a point can be settled from, and where it came from.
     *
     * @param context    the context, or null when the point carries none
     * @param source     {@code checkpoint} (this run's own copy), {@code archive} (an earlier
     *                   run's, kept beside the tree), or {@code none}
     * @param provenance non-null only when the archived file was SUPPLIED rather than captured —
     *                   the text of {@link CheckpointArchive#CONTEXT_PROVENANCE_FILE}, verbatim
     */
    public record CarriedContext(CycleContextData context, String source, String provenance) {
        public static CarriedContext none() {
            return new CarriedContext(null, "none", null);
        }

        public boolean present() {
            return context != null;
        }
    }

    /**
     * Read the carried context for {@code cycleId}: this run's own copy first, then the archived
     * one under {@code treeSource} (the archive directory, when the point comes from an earlier
     * run). A file that exists but cannot be read counts as absent and is logged, not thrown —
     * the rewind reports the absence and carries on, which is the same treatment an unreadable
     * fingerprint gets.
     */
    public CarriedContext readCarriedContext(String cycleId, String treeSource) {
        if (cycleId == null || cycleId.isBlank()) return CarriedContext.none();
        String own = CHECKPOINTS_DIR + "/" + cycleId + "/" + CONTEXT_FILE;
        CycleContextData fromOwn = readContextFile(own, cycleId);
        if (fromOwn != null) return new CarriedContext(fromOwn, "checkpoint", null);

        String archiveDir = treeSource != null && treeSource.startsWith(CheckpointRecord.ARCHIVE_DIR + "/")
                ? treeSource
                : archivePathOf(cycleId).orElse(null);
        if (archiveDir == null) return CarriedContext.none();
        CycleContextData fromArchive = readContextFile(archiveDir + "/" + CheckpointArchive.CONTEXT_FILE, cycleId);
        if (fromArchive == null) return CarriedContext.none();
        String provenance = null;
        try {
            String provenancePath = archiveDir + "/" + CheckpointArchive.CONTEXT_PROVENANCE_FILE;
            if (fileService.exists(provenancePath)) {
                provenance = fileService.readString(provenancePath).strip();
                if (provenance.isEmpty()) provenance = "supplied, with no provenance recorded";
            }
        } catch (IOException | RuntimeException e) {
            provenance = "supplied, provenance unreadable: " + e.getMessage();
        }
        return new CarriedContext(fromArchive, "archive", provenance);
    }

    /**
     * Whether a point can be settled from its own carried context rather than the current one.
     *
     * <p>Disk only, deliberately. This answers a per-row hint on the operator listing, which walks
     * every restorable point — and {@link #archivePathOf} falls back to a graph query when the
     * archive directory is absent, so consulting it here was one Neo4j round trip per row, several
     * hundred per request. The restore path still uses the full lookup, where it is one query for
     * the one point being returned to. A point whose archive is only known to the graph reports
     * false here and restores correctly anyway; the listing understates rather than blocks.
     */
    public boolean hasCarriedContext(CheckpointRecord record) {
        if (record == null || record.cycleId() == null) return false;
        try {
            return fileService.exists(CHECKPOINTS_DIR + "/" + record.cycleId() + "/" + CONTEXT_FILE)
                    || fileService.exists(CheckpointRecord.ARCHIVE_DIR + "/" + record.cycleId()
                            + "/" + CheckpointArchive.CONTEXT_FILE);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private CycleContextData readContextFile(String path, String cycleId) {
        try {
            if (!fileService.exists(path)) return null;
            return objectMapper.readValue(fileService.readString(path), CycleContextData.class);
        } catch (IOException | RuntimeException e) {
            log.warn("T4-DQ: the carried context for {} at {} is unreadable: {}", cycleId, path, e.getMessage());
            return null;
        }
    }

    /**
     * A point from ANY run of this lineage: the local file first, the graph index second.
     *
     * <p>Local first because a point taken by the run that is still going is authoritative and
     * needs no round trip. The graph answers for everything older, which is what makes a rewind
     * reach past the run boundary at all.
     */
    public Optional<CheckpointRecord> readAnyRun(String cycleId) {
        Optional<CheckpointRecord> local = read(cycleId);
        if (local.isPresent()) return local;
        if (checkpointGraphService == null) return Optional.empty();
        return checkpointGraphService.byCycleId(cycleId)
                .map(com.walpro.autobuilder.graph.checkpoint.CheckpointGraphService.StoredCheckpoint::record);
    }

    /**
     * Where a point's archived tree lives, or empty when it kept none.
     *
     * <p>The archive's own layout answers first, because the path is deterministic from the cycle
     * id and the copy is sitting on this machine either way. Requiring the graph to find it made a
     * rewind depend on the database for a file it could see — and, since the graph is optional,
     * made the archive invisible wherever one is not wired.
     */
    public Optional<String> archivePathOf(String cycleId) {
        if (cycleId == null || cycleId.isBlank()) return Optional.empty();
        String conventional = CheckpointRecord.ARCHIVE_DIR + "/" + cycleId;
        if (checkpointArchive.has(conventional)) return Optional.of(conventional);
        if (checkpointGraphService == null) return Optional.empty();
        return checkpointGraphService.byCycleId(cycleId)
                .map(com.walpro.autobuilder.graph.checkpoint.CheckpointGraphService.StoredCheckpoint::archivePath)
                .filter(p -> p != null && !p.isBlank());
    }

    /**
     * Every point this lineage can be returned to, newest first, across runs — the local run's own
     * points plus everything the graph remembers, deduplicated by cycle id with the local copy
     * winning.
     *
     * <p>A point is offered only when something can actually restore it: its own tree snapshot is
     * still present, or its archived source-only copy is. A point with neither is history, not a
     * destination, and listing it would be offering a restore that silently restores less than it
     * claims.
     */
    public List<CheckpointRecord> restorableAcrossRuns(String lineageId, int limit) {
        java.util.LinkedHashMap<String, CheckpointRecord> byCycle = new java.util.LinkedHashMap<>();
        for (CheckpointRecord local : restorableCheckpoints()) {
            if (lineageId != null && !lineageId.equals(local.lineageId())) continue;
            byCycle.put(local.cycleId(), local);
        }
        if (checkpointGraphService != null) {
            for (var stored : checkpointGraphService.forLineage(lineageId, Math.max(1, limit))) {
                CheckpointRecord record = stored.record();
                if (record == null || record.cycleId() == null) continue;
                if (byCycle.containsKey(record.cycleId())) continue;
                if (!record.complete()) continue;
                boolean restorable = treeStillPresent(record)
                        || checkpointArchive.has(stored.archivePath())
                        || archivePathOf(record.cycleId()).isPresent();
                if (restorable) byCycle.put(record.cycleId(), record);
            }
        }
        List<CheckpointRecord> out = new java.util.ArrayList<>(byCycle.values());
        out.sort(java.util.Comparator.comparing(CheckpointRecord::cycleId).reversed());
        return out;
    }

    /**
     * Every point a PERSON may return to, newest first: this project's own, from this run and earlier ones.
     *
     * <p>T4-KO: a point from before a reset belongs to another lineage, which is another project with its own journal,
     * and the restore refuses it; listing it would offer a restore that cannot happen. Wider than what the loop may
     * choose on its own -- see {@link #autoRewindCandidates()}.
     */
    public List<CheckpointRecord> allRestorablePoints(int limit) {
        return restorableAcrossRuns(runIdentityService.lineageId(), limit);
    }

    /** Every checkpoint cycle id present on disk, oldest first (cycle ids sort chronologically). */
    public List<String> listCheckpointCycles() {
        List<String> cycles = new ArrayList<>();
        try {
            if (!fileService.exists(CHECKPOINTS_DIR)) return cycles;
            for (Path dir : fileService.listSubfolders(CHECKPOINTS_DIR)) {
                cycles.add(dir.getFileName().toString());
            }
        } catch (IOException e) {
            log.warn("T4-DQ: could not list checkpoints: {}", e.getMessage());
        }
        cycles.sort(Comparator.naturalOrder());
        return cycles;
    }

    /**
     * The root goal's status as of a point, folded from the SAME goal history a restore there
     * would apply — so what this predicts and what the rewind actually produces cannot disagree.
     *
     * <p>Empty when the log records nothing about that root so early, which is not evidence that
     * it was settled.
     */
    public Optional<com.walpro.autobuilder.run.goal.GoalStatus> rootGoalStatusAt(CheckpointRecord record) {
        if (record == null || record.rootGoalId() == null) return Optional.empty();
        try {
            var fold = goalTransitionLog.foldAtForLineage(
                    record.goalTransitionSeq(), record.lineageId());
            if (!fold.historyAvailable()) return Optional.empty();
            return Optional.ofNullable(fold.statuses().get(record.rootGoalId()));
        } catch (RuntimeException e) {
            log.debug("T4-DQ: could not fold goal history at {}: {}", record.cycleId(), e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Whether the loop could still WORK from a point, as opposed to merely restore it correctly.
     *
     * <p><b>The distinction cost a field run, 2026-09-03.</b> The grind policy backed out of a
     * stalled path onto the newest point that had landed a merge — and that point's root goal was
     * already COMPLETED, because it belonged to an earlier run of the lineage that had finished.
     * The restore itself was faultless: twelve holders, three goal statuses, no divergence, no
     * failures. The very next cycle read a completed root, concluded {@code GOAL_FULFILLED} and
     * paused. The run had backed out of a bad path onto a terminal one, and five older merged
     * points whose root was still ACTIVE were passed over to reach it.
     *
     * <p>So "this cycle landed work" is not on its own a reason to go back somewhere. A point is
     * somewhere to CONTINUE from only while there is still something left to do there.
     *
     * <p>Unknown is deliberately not treated as settled: only a positively recorded terminal
     * status disqualifies a point, so a missing or unreadable history costs the loop nothing.
     */
    public boolean canContinueFrom(CheckpointRecord record) {
        return rootGoalStatusAt(record)
                .map(status -> status == com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE)
                .orElse(true);
    }

    /**
     * The points an AUTOMATIC rewind may target, newest first. Two conditions, and the operator
     * listing applies neither, because both are about what the LOOP should decide on its own.
     *
     * <ol>
     *   <li><b>Still open.</b> See {@link #canContinueFrom}: a point whose root goal was already
     *       settled restores perfectly and then halts on the next cycle.</li>
     *   <li><b>This project's own.</b> The points on this disk of this lineage: the runs a Continue
     *       joined into one (T4-EG: a stop and a restart are not a boundary, the project goes on as it
     *       was). Reaching into the cross-run index -- archived points, other lineages -- is off by
     *       default, and deliberately so: that is how a stalled run once ended up adopting a FINISHED
     *       one's state, and which work to go back to there is a judgement a person should make while
     *       looking at the runs, not one a grind detector should make at 3am. The capability stays
     *       available and stays exercised by hand.</li>
     * </ol>
     *
     * <p>With the switch on, the source widens to the whole lineage rather than only what is on
     * this disk, so an enabled cross-run rewind can reach a point whose tree survives only in the
     * archive. With it off the local directory is enough, since anything else is out of scope by
     * definition.
     */
    public List<CheckpointRecord> autoRewindCandidates() {
        List<CheckpointRecord> source = autoCrossRunEnabled
                ? restorableAcrossRuns(runIdentityService.lineageId(), ACROSS_RUN_LIMIT)
                : restorableCheckpoints();
        String lineageId = runIdentityService.lineageId();
        return source.stream()
                .filter(record -> autoCrossRunEnabled
                        || java.util.Objects.equals(record.lineageId(), lineageId))
                .filter(this::canContinueFrom)
                .toList();
    }

    /**
     * The checkpoints that could actually be rewound to, newest first — a checkpoint whose tree
     * snapshot has since been cleared is listed nowhere, because offering it would be offering a
     * restore that silently restores less than it claims.
     */
    public List<CheckpointRecord> restorableCheckpoints() {
        List<CheckpointRecord> out = new ArrayList<>();
        List<String> cycles = listCheckpointCycles();
        for (int i = cycles.size() - 1; i >= 0; i--) {
            // An INCOMPLETE checkpoint is not offered. A holder that refused capture would be
            // restored to its start-of-run value instead of the value it actually had, which is a
            // rewind that silently changes a decision — the failure mode this design exists to
            // avoid. Better to fall through to the halt the loop would have taken anyway.
            read(cycles.get(i))
                    .filter(CheckpointRecord::restorable)
                    .filter(CheckpointRecord::complete)
                    .filter(this::treeStillPresent)
                    .ifPresent(out::add);
        }
        return out;
    }

    boolean treeStillPresent(CheckpointRecord record) {
        try {
            return fileService.exists(record.snapshotPath());
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * The T4-CA state stamp of a checkpoint's tree snapshot — what the tree was like at that
     * point, as recorded when the snapshot was written. Read rather than re-derived: the stamp is
     * a fact about the cycle, and re-probing it later would answer about a different moment.
     */
    public Optional<com.walpro.autobuilder.build.MutationSnapshotService.SnapshotState>
            snapshotStateOf(String cycleId) {
        return read(cycleId).flatMap(record -> {
            String path = record.snapshotPath() + "/"
                    + com.walpro.autobuilder.build.MutationSnapshotService.SNAPSHOT_STATE_FILE;
            try {
                if (!fileService.exists(path)) return Optional.empty();
                return Optional.of(objectMapper.readValue(fileService.readString(path),
                        com.walpro.autobuilder.build.MutationSnapshotService.SnapshotState.class));
            } catch (IOException | RuntimeException e) {
                log.debug("T4-DQ: snapshot state for {} unreadable: {}", cycleId, e.getMessage());
                return Optional.empty();
            }
        });
    }

    /** Where a checkpoint's captured {@code cache/} copy lives. */
    public String cacheCopyPath(String cycleId) {
        return CHECKPOINTS_DIR + "/" + cycleId + "/" + CACHE_DIR;
    }

    private boolean copyCache(String checkpointDir) {
        try {
            if (!fileService.exists(CACHE_DIR)) return false;
            fileService.copyFolder(CACHE_DIR, checkpointDir + "/" + CACHE_DIR);
            return true;
        } catch (IOException | RuntimeException e) {
            log.debug("T4-DQ: cache copy for {} skipped: {}", checkpointDir, e.getMessage());
            return false;
        }
    }

    private void prune() {
        if (retainCheckpoints <= 0) return;
        List<String> cycles = listCheckpointCycles();
        int excess = cycles.size() - retainCheckpoints;
        for (int i = 0; i < excess; i++) {
            try {
                fileService.deleteRecursively(CHECKPOINTS_DIR + "/" + cycles.get(i));
            } catch (IOException e) {
                log.debug("T4-DQ: could not prune checkpoint {}: {}", cycles.get(i), e.getMessage());
            }
        }
    }
}
