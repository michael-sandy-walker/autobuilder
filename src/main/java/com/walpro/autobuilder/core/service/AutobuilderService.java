package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.checkpoint.CheckpointableState;
import com.walpro.autobuilder.core.checkpoint.StateBucket;
import com.walpro.autobuilder.core.checkpoint.StateHolder;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import com.walpro.autobuilder.core.bootstrap.BuildSystemBootstrap;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.lifecycle.*;
import com.walpro.autobuilder.graph.core.OrchestrationSnapshot;
import com.walpro.autobuilder.graph.core.OrchestrationSnapshotService;
import com.walpro.autobuilder.memory.sms.SmsCycleIngestor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.walpro.autobuilder.client.LlmCircuitBreaker;
import com.walpro.autobuilder.config.AutobuilderConfigProperties;
import com.walpro.autobuilder.core.init.StartMode;
import com.walpro.autobuilder.core.init.StartModeService;
import com.walpro.autobuilder.core.init.SystemResetConfig;
import com.walpro.autobuilder.core.persistence.CyclePersistenceService;
import com.walpro.autobuilder.goal.CoverageReviewResult;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;

import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

@Slf4j
@Service
@RequiredArgsConstructor
@StateHolder(value = StateBucket.CAPTURE,
        note = "stagnation, zero-work, exhaustion and fingerprint-repeat counters plus the pause "
                + "flag decide promotion, division and halting")
public class AutobuilderService implements CheckpointableState {

    private final SeedCoordinator seedCoordinator;
    private final BuildSystemBootstrap buildSystemBootstrap;
    private final FileService fileService;
    private final AutobuilderConfigProperties autobuilderConfig;
    private final SystemResetConfig systemResetConfig;
    private final CycleContextCoordinator contextCoordinator;
    private final CycleExecutor cycleExecutor;

    /** T3-BY: preserve every N merged cycles during the run; 0 disables (terminal-only, pre-T3-BY). */
    @org.springframework.beans.factory.annotation.Value("${autobuilder.preserve.interval-cycles:10}")
    private int preserveIntervalCycles;

    /** Merged cycles since the last mid-run preserve. */
    private int cyclesSincePreserve;
    private final CyclePersistenceService cyclePersistenceService;
    private final CycleLoggingService cycleLoggingService;
    private final SmsCycleIngestor smsCycleIngestor;
    private final GoalPlannerService goalPlannerService;

    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /** T4-DK: the digest of the adopted tree, recorded at adoption. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.AdoptionManifest adoptionManifest;

    /** T4-DY slice B: the exhaustion runaway is reported to the one home for "stuck". */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.stuck.StuckLayer stuckLayer;

    /**
     * T4-CA: optional — preserves the best verified snapshot at the pause transition. Null in
     * pure-unit tests, where the halt path behaves exactly as before.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.persistence.PreservedArtifactService preservedArtifactService;

    /** T6-T: the operator's suite on the merged tree -- a merge that improves on the preserved copy preserves now. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.OperatorSuiteMeasure suiteMeasure;

    /**
     * T2-EQ: optional — asks whether the artifact can be packaged before the run halts. Null in
     * pure-unit tests, where the halt path behaves exactly as before.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.PreHaltPackagingCheck preHaltPackagingCheck;

    /**
     * T4-CD slice 2: optional — writes the run end report (terminal self-description) once per
     * pause episode, at the same home as T4-CA preserve. Null in pure-unit tests.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.persistence.RunEndReportService runEndReportService;

    /**
     * T4-FC: after each end report, Autobuilder drafts what its own code should change from this run, checks the
     * drafts and records them (off the cycle thread). Null in pure-unit tests.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.propose.ProposeStep proposeStep;

    /** T4-DP: names how this run begins and refuses a mode the tree cannot support. */
    @Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.init.StartModeService startModeService;

    /** T4-CQ: records an adopted tree's member-protected text; optional, so narrow tests need not wire it. */
    @Autowired(required = false)
    private com.walpro.autobuilder.core.build.ProtectedPaths protectedPaths;

    /**
     * T4-DR: the tree-property repairs, shared with the merge path. Applied once to the tree a
     * CONTINUE_LINEAGE run is handed, because a merge is an event that run may never have.
     */
    @Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.build.StructuralTreeRepair structuralTreeRepair;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.build.StagedLineageRepair stagedLineageRepair;

    @Autowired(required = false)
    private com.walpro.autobuilder.capability.adapter.KernelArtifactPublisher kernelPublisher;

    @Autowired(required = false)
    private com.walpro.autobuilder.capability.adapter.LegacyProjectKernel projectKernel;

    /** T2-ES: the one home for injecting work items. Optional, as in every other caller. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector blockerSubgoalInjector;

    /** T2-ES: derives the peer differences the escalation names. Optional, as the other analyzers are. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.analysis.structure.WiringFactsAnalyzer wiringFactsAnalyzer;

    /** T2-ES: lets the disagreement threshold be tuned like the structural-defect one. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.core.tuning.TuningParameterStore tuningParameterStore;

    private final LlmCircuitBreaker llmCircuitBreaker;
    private final com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker rootConvergenceTracker;
    private final com.walpro.autobuilder.goal.GoalConsolidationService goalConsolidationService;
    private final OrchestrationSnapshotService orchestrationSnapshotService;
    private final com.walpro.autobuilder.core.init.RunIdentityService runIdentityService;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * T4-EL: an operator rewind that arrived while a cycle held the lock, performed at the start of
     * the next tick. A second request before then replaces the first: the operator's latest choice
     * of where to go back to is the one that counts.
     */
    private final java.util.concurrent.atomic.AtomicReference<QueuedRewind> queuedOperatorRewind =
            new java.util.concurrent.atomic.AtomicReference<>();

    private record QueuedRewind(String toCycleId, com.walpro.autobuilder.core.checkpoint.CacheMode mode) {
    }

    /**
     * T4-EL: what became of an operator's rewind request -- performed at once ({@code result} set),
     * queued for the next cycle boundary ({@code queued}), or not possible here (neither: no
     * checkpointing in this context).
     */
    public record OperatorRewindRequest(com.walpro.autobuilder.core.checkpoint.RewindService.Result result,
                                        boolean queued) {
    }

    /**
     * Executed context (bootstrap or normal cycle).
     * May be {@code null} before the first successful run.
     */
    private volatile CycleContextData context;

    /**
     * Backstop counter (T1-AK): incremented each time a subgoal is marked GIVEN_UP without a
     * preceding merge. Reset to zero on every successful merge. When it reaches
     * maxConsecutiveSubgoalExhaustionsWithoutMerge the loop is escalated to GOAL_EXHAUSTED +
     * SYSTEM_PAUSED.
     */
    private int consecutiveSubgoalExhaustionsWithoutMerge = 0;

    /**
     * T1-AH: stagnation circuit breaker counter. Incremented each time a cycle ends STAGNATING
     * without a merge. Reset on every successful merge. Activates the circuit breaker flag at
     * STAGNATION_BREAKER_THRESHOLD; escalates to SYSTEM_PAUSED at STAGNATION_PAUSE_THRESHOLD.
     */
    private int consecutiveStagnatingCyclesWithoutMerge = 0;
    private static final int STAGNATION_BREAKER_THRESHOLD = 5;
    private static final int STAGNATION_PAUSE_THRESHOLD = 10;

    /**
     * T1-FL: the pause reason reserved for LlmCircuitBreaker-caused pauses. Only pauses carrying
     * exactly this reason auto-resume when the breaker's timed cooldown elapses.
     */
    private static final String LLM_BREAKER_PAUSE_REASON = "llm-circuit-breaker";
    /** The pause reason and end-report reason of a run that reached its goal (also read by the home screen). */
    public static final String GOAL_FULFILLED_REASON = "goal-fulfilled";

    /**
     * T1-GC: the floor and ceiling for backing off after a cycle that could not even start.
     *
     * <p><b>The invariant: a cycle that FAILS must not retry faster than a cycle that SUCCEEDS.</b>
     * The scheduler's {@code fixedDelay} is the pause between cycles, and the {@code fast} profile
     * compresses it to 1ms on the stated premise that it "only removes time the loop spends
     * waiting/probing". That premise holds for a healthy cycle, whose cost is dominated by model
     * inference, and is VOID for one that aborts in microseconds. On 2026-09-19 Neo4j went away
     * and {@code prepareRuntimeContext} began failing in ~8ms, so the 1ms delay became the only
     * thing between iterations: <b>29,500 aborted cycles in 230 seconds (128/sec) and 231 MB of
     * log</b>, with the host already under the memory pressure that had killed the database.
     *
     * <p>Both numbers are the project's own cadences rather than invented ones: 1s is the
     * {@code @Scheduled} annotation's default delay — this codebase's statement of an ordinary
     * tick — and 60s is the documented scheduler cadence. Escalation is doubling, as
     * {@link com.walpro.autobuilder.client.LlmCircuitBreaker}'s cooldown is, because the same
     * shape of problem is being solved: a dependency that may come back, where retrying hard
     * helps nobody and costs the host.
     */
    private static final long CONTEXT_BACKOFF_FLOOR_MS = 1_000L;
    private static final long CONTEXT_BACKOFF_CAP_MS = 60_000L;

    /** T1-GC: consecutive cycles that could not prepare a context. Reset by any success. */
    private int consecutiveContextFailures;

    /** T1-GC: wall-clock before which the next tick is skipped outright. 0 = no backoff active. */
    private long contextRetryNotBefore;

    /**
     * T1-GC: wall clock, overridable so a test can serve a backoff without waiting it out. Same
     * seam and same default as {@code RootConvergenceTracker}'s, which exists for the same reason.
     */
    @Setter
    private java.util.function.LongSupplier clock = System::currentTimeMillis;

    /**
     * T2-AP: score plateau detection. Tracks the score at the last evaluation so we can detect
     * a flat band across consecutive cycles. NaN until the first evaluation runs.
     */
    private double lastEvaluatedScore = Double.NaN;

    /**
     * T2-CD: consecutive cycles where evolution produced the same fingerprint (REPETITION_DETECTED).
     * When this reaches SAME_FINGERPRINT_FULFILLED_THRESHOLD and the current subgoal has no
     * acceptance criteria, the snapshot eval score is checked; if stable and above 0.75, the
     * subgoal is promoted to FULFILLED rather than continuing to churn.
     */
    private int consecutiveSameFingerprintCycles = 0;

    /**
     * T1-EB: consecutive cycles that produced zero useful work (no merge, no mutation proposed,
     * no agent executed) while BUILD_BROKEN is active. Reset on any merge or agent execution.
     * When this reaches zeroWorkDeadlockLimit, the loop emits GOAL_EXHAUSTED + SYSTEM_PAUSED.
     */
    private int consecutiveZeroWorkCycles = 0;

    /**
     * T1-EI: consecutive cycles where the planner emitted proposals that were all dedup-blocked
     * (skipped &gt; 0, injected == 0) without an intervening merge. When this reaches
     * {@link #plannerEmptyOutputLimit}, the loop emits GOAL_EXHAUSTED + SYSTEM_PAUSED to break
     * the planner-output-truncated spiral. Reset on any merge or any successful injection.
     */
    private int consecutivePlannerEmptyOutputCycles = 0;

    private static final int SAME_FINGERPRINT_FULFILLED_THRESHOLD = 3;

    /** T6-U: the halt reason when only a requirement no kept test answers stands between the root and closure. */
    static final String UNANSWERABLE_HALT = "requirement-no-test-answers";

    /**
     * T4-CJ slice 2: may this snapshot be used as proof of progress in the CURRENT run?
     *
     * <p>The orchestration graph accumulates across every run of a lineage and the snapshot's
     * anchor is time-ordered, so on a resumed run the newest attempt for a goal can belong to a
     * PREVIOUS run. That is legitimate continuation context to show an agent, but it is not this
     * run's own evidence and must not drive a completion decision.
     *
     * <p>Fails CLOSED on a missing stamp: a row written before the stamp existed is unattributable,
     * and an unattributable row is exactly the case this check exists to reject.
     */
    static boolean isThisRunsEvidence(OrchestrationSnapshot snapshot, String currentRunId) {
        return snapshot != null
                && snapshot.attemptRunId() != null
                && currentRunId != null
                && snapshot.attemptRunId().equals(currentRunId);
    }
    private static final int PLATEAU_THRESHOLD = 5;
    private static final double PLATEAU_BAND = 0.03;

    /**
     * T1-BY: cap on how many consecutive times the T1-BP merge-suppression can fire for the
     * same subgoal without allowing eviction. Prevents immortal-subgoal deadlocks when a
     * subgoal keeps producing accepted-but-plateau merges indefinitely.
     */
    private static final int MAX_SUPPRESSED_EVICTIONS = 3;

    // How many subgoals in a row may be exhausted without a merge before the run ends GOAL_EXHAUSTED.
    @Value("${autobuilder.goal.max-consecutive-subgoal-exhaustions:5}")
    private int maxConsecutiveSubgoalExhaustionsWithoutMerge = 5;

    /** T2-EI slice 1b: per-subgoal exhaustion-retry counter, cleared on any merged cycle. */
    private final java.util.Map<String, Integer> subgoalRetryCount = new java.util.HashMap<>();

    /** Minimum GIVEN_UP children required before per-parent exhaustion fires (floor for the majority rule). */
    @Value("${autobuilder.goal.min-exhausted-children-floor:5}")
    private int minExhaustedChildrenFloor = 5;

    /** T1-EB: consecutive zero-work cycles with BUILD_BROKEN that trigger the deadlock halt. */
    @Value("${autobuilder.deadlock.zero-work-limit:5}")
    private int zeroWorkDeadlockLimit = 5;

    /** T1-EI: consecutive planner empty-output cycles that trigger the planner-amputation halt. */
    @Value("${autobuilder.deadlock.planner-empty-output-limit:5}")
    private int plannerEmptyOutputLimit = 5;

    /**
     * Controls whether the Autobuilder bootstrap cycle is executed on startup.
     * Default: true (enabled in normal runtime).
     * In tests, we set this to false via application-test.properties.
     */
    @Value("${autobuilder.bootstrap.enabled:true}")
    private boolean bootstrapEnabled = true;

    /**
     * Controls whether the scheduled runAutobuilderCycle() should actually run.
     * Default: true in normal runtime. In tests: false.
     */
    @Value("${autobuilder.scheduler.enabled:true}")
    private boolean schedulerEnabled = true;

    private boolean schedulerDisabledNoted;
    /** T4-MC: cycles handed to the executor, so a requested cycle can say whether it ran. Read and written under the lock. */
    private long cyclesRun;
    /** T1-GO: the reason of a pause taken at once because the scheduler is off, or null. */
    private String pausedWithoutScheduler;

    private boolean systemPaused = false;

    /**
     * T4-DP: the start was refused, so this run never initialised. The scheduler must not cycle on
     * a tree nobody confirmed — the refusal exists precisely to leave the disk untouched, and a
     * loop that then starts working defeats it.
     */
    private volatile boolean startRefused = false;

    /**
     * T4-CQ: adopted, but with nothing to work towards yet.
     *
     * <p>{@code ADOPT_PROJECT} deliberately does not invent a goal for a codebase the loop did not
     * write. It then has to actually WAIT for one, which is not the same as being refused: the
     * start succeeded, the tree is adopted, and only the purpose is missing. Cycling anyway walks
     * into the planner's no-goals fallback, which then invented placeholder parent ids; the first
     * lookup of one threw {@code Parent goal not found}, which is how the first adopted run died
     * at boot. (The fallback now points at the real root, or changes nothing when there is none.)
     */
    private volatile boolean awaitingGoal = false;

    /** T5-BF follow-up: guards {@link #emitSystemPausedOnce} — one behaviour event per pause
     *  episode. Reset alongside {@code systemPaused} on the first provably-unpaused tick. */
    private boolean pauseEventEmitted = false;

    /** T4-CD slice 2: guards the end report write — one end report per pause episode. */
    private boolean endReportWrittenThisEpisode = false;

    /**
     * T4-DQ: takes the per-cycle checkpoint. Optional so the unit tests that construct this
     * service by hand need no stub; without it the loop simply cannot rewind.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.checkpoint.CheckpointService checkpointService;

    /**
     * T4-DQ slice 3: consulted when the convergence brake decides the run is grinding, so it backs
     * out to its last point that landed work instead of dying there. Optional for the same reason;
     * absent means the halt behaves exactly as it always has.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.checkpoint.RewindPolicy rewindPolicy;

    /**
     * T4-DQ: the operator's rewind goes through this service rather than straight to the
     * {@link com.walpro.autobuilder.core.checkpoint.RewindService}, because the restore alone is
     * not the whole rewind — see {@link #settleAfterRewind}. Optional for the same reason as the policy.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.checkpoint.RewindService rewindService;

    /**
     * T4-DQ slice 4: optional — at the run terminal, ends the run on the path that got furthest
     * rather than the one it was last on. Absent leaves the terminal exactly as it was.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.core.checkpoint.BranchExplorer branchExplorer;

    /** T4-BP step 1: criteria verification on the #NoDiff route — optional, wired by Spring if present. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @lombok.Setter
    private com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService criteriaVerificationService;

    // ---------------------------------------------------------------------------------
    // T4-DQ: checkpoint / rewind
    // ---------------------------------------------------------------------------------

    /**
     * The run-level brakes: every counter that decides promotion, division, escalation or halting,
     * plus the pause flags. This is the largest single block of decision-bearing state in the
     * loop and none of it was ever persisted — a run that was three zero-work cycles from a
     * deadlock escalation and one from a stagnation promotion would, without this, come back from
     * a rewind at zero on both.
     *
     * <p>{@code context} is absent: the cycle context has its own durable home
     * ({@code mutations/<cycleId>/meta.json}), which the checkpoint references rather than copies.
     * {@code preserveIntervalCycles} and the limit fields are configuration.
     */
    public record Snapshot(int cyclesSincePreserve,
                           int consecutiveSubgoalExhaustionsWithoutMerge,
                           int consecutiveStagnatingCyclesWithoutMerge,
                           double lastEvaluatedScore,
                           int consecutiveSameFingerprintCycles,
                           int consecutiveZeroWorkCycles,
                           int consecutivePlannerEmptyOutputCycles,
                           java.util.Map<String, Integer> subgoalRetryCount,
                           boolean systemPaused,
                           boolean pauseEventEmitted,
                           boolean endReportWrittenThisEpisode) {}

    @Override
    public String stateKey() {
        return "runBrakes";
    }

    @Override
    public Object captureState() {
        return new Snapshot(cyclesSincePreserve, consecutiveSubgoalExhaustionsWithoutMerge,
                consecutiveStagnatingCyclesWithoutMerge, lastEvaluatedScore,
                consecutiveSameFingerprintCycles, consecutiveZeroWorkCycles,
                consecutivePlannerEmptyOutputCycles, new java.util.TreeMap<>(subgoalRetryCount),
                systemPaused, pauseEventEmitted, endReportWrittenThisEpisode);
    }

    @Override
    public void restoreState(com.fasterxml.jackson.databind.JsonNode state,
                             com.fasterxml.jackson.databind.ObjectMapper mapper) {
        cyclesSincePreserve = 0;
        consecutiveSubgoalExhaustionsWithoutMerge = 0;
        consecutiveStagnatingCyclesWithoutMerge = 0;
        lastEvaluatedScore = Double.NaN;
        consecutiveSameFingerprintCycles = 0;
        consecutiveZeroWorkCycles = 0;
        consecutivePlannerEmptyOutputCycles = 0;
        subgoalRetryCount.clear();
        systemPaused = false;
        pauseEventEmitted = false;
        pausedWithoutScheduler = null;
        endReportWrittenThisEpisode = false;
        if (state == null || state.isNull()) return;
        Snapshot snapshot = mapper.convertValue(state, Snapshot.class);
        cyclesSincePreserve = snapshot.cyclesSincePreserve();
        consecutiveSubgoalExhaustionsWithoutMerge = snapshot.consecutiveSubgoalExhaustionsWithoutMerge();
        consecutiveStagnatingCyclesWithoutMerge = snapshot.consecutiveStagnatingCyclesWithoutMerge();
        lastEvaluatedScore = snapshot.lastEvaluatedScore();
        consecutiveSameFingerprintCycles = snapshot.consecutiveSameFingerprintCycles();
        consecutiveZeroWorkCycles = snapshot.consecutiveZeroWorkCycles();
        consecutivePlannerEmptyOutputCycles = snapshot.consecutivePlannerEmptyOutputCycles();
        if (snapshot.subgoalRetryCount() != null) subgoalRetryCount.putAll(snapshot.subgoalRetryCount());
        systemPaused = snapshot.systemPaused();
        pauseEventEmitted = snapshot.pauseEventEmitted();
        endReportWrittenThisEpisode = snapshot.endReportWrittenThisEpisode();
    }

    /**
     * T4-DQ: whether the loop is halted. Read by the operator rewind endpoint, which refuses to
     * replace {@code output/} and rewrite goal state underneath a cycle that is still running.
     */
    public boolean isPaused() {
        return systemPaused;
    }

    public Optional<CycleContextData> getContext() {
        return Optional.ofNullable(context);
    }

    /**
     * T4-ED: why the loop has stopped, when it has -- a terminal or a person's pause. Empty while it runs, and
     * while it only waits for the model endpoint to come back, which is not an end.
     */
    public Optional<String> haltReason() {
        if (!systemPaused) return Optional.empty();
        if (context == null) return Optional.ofNullable(pausedWithoutScheduler);
        // A fulfilled run carries no pausedReason (see the GOAL_FULFILLED branch of the tick).
        if (context.cycleResultState() == CycleResultState.GOAL_FULFILLED) return Optional.of(GOAL_FULFILLED_REASON);
        String reason = context.pausedReason();
        if (LLM_BREAKER_PAUSE_REASON.equals(reason)) return Optional.empty();
        return Optional.of(reason == null || reason.isBlank() ? "paused" : reason);
    }

    /**
     * Banks an output-verification pass map onto the subgoal. When the subgoal declared no
     * acceptance criteria, the verified statement was its description (see
     * {@code CriteriaVerificationService.verifyAndRecord}) — declare it as the goal's criterion
     * before banking, otherwise the T2-DR closure ledger still blocks the goal as
     * "no acceptanceCriteria declared" despite the verified observation.
     */
    private void bankVerifiedCriteria(String subGoalId, CycleContextData ctx, Map<Integer, Boolean> verified) {
        java.util.List<String> declared = ctx.currentSubGoalCriteria();
        if ((declared == null || declared.isEmpty()) && ctx.currentSubGoalDescription() != null) {
            goalPlannerService.setAcceptanceCriteria(subGoalId, java.util.List.of(ctx.currentSubGoalDescription()));
        }
        goalPlannerService.saveCriteriaPassStatus(subGoalId, verified);
    }

    /** T4-BP-4: texts of the criteria the verification graded ✗ (1-based pass-map indices). */
    private static java.util.List<String> unmetCriteriaTexts(CycleContextData ctx, Map<Integer, Boolean> verified) {
        java.util.List<String> declared = ctx.currentSubGoalCriteria();
        if (declared == null || declared.isEmpty()) return java.util.List.of();
        java.util.List<String> unmet = new java.util.ArrayList<>();
        for (Map.Entry<Integer, Boolean> e : verified.entrySet()) {
            int idx = e.getKey() - 1;
            if (!e.getValue() && idx >= 0 && idx < declared.size()) {
                unmet.add(declared.get(idx));
            }
        }
        return unmet;
    }

    /**
     * T4-BZ-3 (Q-d): operator/REST injection for request-family kinds — enqueues on the
     * request channel instead of writing the stored signal map. Same locking/no-context
     * contract as {@link #injectSignal}.
     */
    public void injectRequest(ChannelRequest request) {
        if (request == null) return;
        lock.lock();
        try {
            if (context == null) {
                log.debug("injectRequest {} ignored — no context yet", request.kind());
                return;
            }
            context = context.issueRequest(request);
            log.info("injectRequest: {} urgency={} source={}", request.kind(), request.urgency(), request.source());
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-BZ-4 (Q-d): operator/REST grant of a role's participation window — WINDOW-family
     * names grant/refresh instead of writing the stored signal map. Same locking/no-context
     * contract as {@link #injectSignal}.
     */
    public void injectWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow window) {
        if (window == null) return;
        lock.lock();
        try {
            if (context == null) {
                log.debug("injectWindow {} ignored — no context yet", window.role());
                return;
            }
            context = context.grantWindow(window);
            log.info("injectWindow: {} boost={} source={}", window.role(), window.boost(), window.source());
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-BZ-5: the pause toggle — REST pause and TOGGLE-family injection set a recorded
     * reason; {@link #clearHaltSignals} clears it.
     */
    public void pause(String reason) {
        lock.lock();
        try {
            if (!schedulerEnabled) {
                // T1-GO: the tick turns a recorded pause into a halt, and with the scheduler off no tick
                // ever does -- the stop was asked for and the run never ended. Holding the lock means no
                // cycle is under way, and none will start on its own, so the halt is now.
                String why = reason != null ? reason : "user-pause";
                if (context != null) context = context.withPausedReason(why);
                pausedWithoutScheduler = why;
                systemPaused = true;
                log.info("pause: reason={} -- the scheduler is off, so the run halts at once", why);
                if (context != null) emitSystemPausedOnce(context.cycleName(), why, 0);
                return;
            }
            if (context == null) {
                log.debug("pause({}) ignored — no context yet", reason);
                return;
            }
            context = context.withPausedReason(reason != null ? reason : "user-pause");
            log.info("pause: reason={}", reason);
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-BZ-5: operator switch (formerly the REST-injected STEERING_SUPPRESS signal).
     */
    public void setOperatorSwitch(SignalType type, boolean on) {
        lock.lock();
        try {
            if (context == null) {
                log.debug("setOperatorSwitch({}, {}) ignored — no context yet", type, on);
                return;
            }
            if (BasicSignals.STEERING_SUPPRESS.equals(type)) {
                context = context.withSteeringSuppressed(on);
            }
            log.info("setOperatorSwitch: {} = {}", type.name(), on);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Removes a single signal by type from the carried-over cycle context.
     * No-op when no context exists. Safe to call from REST handlers.
     */
    public void removeSignal(SignalType type) {
        if (type == null) return;
        lock.lock();
        try {
            if (context == null) {
                log.debug("removeSignal {} ignored — no context yet", type);
                return;
            }
            // T4-BZ-3: consumeRequest clears both carriers (open request + stored twin), so
            // DELETE keeps working for every family during the migration. T4-BZ-4: a ROLE_*
            // name additionally revokes the participation window (all carriers clear).
            context = context.consumeRequest(type);
            String role = com.walpro.autobuilder.core.lifecycle.BasicSignals.roleNameFor(type);
            if (role != null) {
                context = context.revokeWindow(role);
            }
            // T4-BZ-5: toggles clear their carriers too.
            if (BasicSignals.SYSTEM_PAUSED.equals(type)) {
                context = context.withPausedReason(null);
            } else if (BasicSignals.STEERING_SUPPRESS.equals(type)) {
                context = context.withSteeringSuppressed(false);
            }
            log.info("removeSignal: {} removed", type);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Clears the halt signals ({@code SYSTEM_PAUSED} and {@code GOAL_EXHAUSTED}) from the
     * carried-over cycle context and flips the result state back to {@code CONTINUE} so the
     * scheduler resumes on the next tick. No-op when no context exists (service not warmed).
     * Intended for the "resume loop" action in the UI and for coverage-review follow-ups.
     */
    public void clearHaltSignals() {
        lock.lock();
        try {
            if (pausedWithoutScheduler != null) {
                // T1-GO: the halt pause() set at once is lifted here, since no tick will lift it.
                pausedWithoutScheduler = null;
                systemPaused = false;
                pauseEventEmitted = false;
            }
            if (context == null) {
                log.debug("clearHaltSignals ignored — no context yet");
                return;
            }
            context = context
                    .withPausedReason(null)
                    .withGoalExhaustedReason(null)
                    .withCycleResultState(CycleResultState.CONTINUE);
            log.info("clearHaltSignals: pause + goal-exhausted reasons cleared — loop will resume on next cycle");
        } finally {
            lock.unlock();
        }
    }

    @PostConstruct
    public void init() throws IOException {
        if (!bootstrapEnabled) {
            log.warn("Autobuilder bootstrap disabled via configuration (autobuilder.bootstrap.enabled=false)");
            return;
        }

        // T4-DP: how this run begins, said once and checked against what is actually in the tree.
        // The check is not ceremony: NEW_PROJECT clears output/, the standard entry point defaulted
        // to it, and on 2026-09-03 the target was a codebase the loop had not written.
        StartModeService.Decision start = startModeService != null
                ? startModeService.decide()
                : null;
        if (start != null && !start.allowed()) {
            log.warn("T4-DP: refusing to start in {} — {}", start.mode(), start.explanation());
            log.warn("T4-DP: nothing on disk has been touched. Set autobuilder.start.mode to a mode "
                    + "this tree supports, then restart.");
            startRefused = true;
            return;
        }
        performStart(start);
        StartMode startedAs = start != null ? start.mode() : StartMode.NEW_PROJECT;
        // T4-CQ: the adopted text is the authority for "keep what exists"; it is recorded before any
        // cycle can write, and a baseline already there (a restart of the same adoption) is kept.
        if (startedAs == StartMode.ADOPT_PROJECT && protectedPaths != null) protectedPaths.recordAdoptionBaseline();
        // T4-DK: and the digest of every adopted file, so "was anything changed?" is a fact, not a reading.
        if (startedAs == StartMode.ADOPT_PROJECT && adoptionManifest != null) adoptionManifest.recordIfAbsent();
        if (startedAs == StartMode.ADOPT_PROJECT && goalPlannerService.getRootGoal() == null) {
            awaitingGoal = true;
            log.warn("T4-CQ: adopted {} and it has no goal yet, so the loop is waiting rather than "
                    + "cycling. Read it with GET /autobuilder/cold-read and set one with "
                    + "POST /autobuilder/goal.", startModeService != null
                            ? startModeService.situation() : "this tree");
            return;
        }
        repairInheritedTree(startedAs);
        firstCycleWhenReady = true;
    }

    /** T4-EG: the first cycle is owed once the application is up (see {@link #runFirstCycle}). */
    private volatile boolean firstCycleWhenReady = false;

    /**
     * The first cycle, once every bean exists. It used to run at the end of {@code init}, inside this bean's own
     * creation, so the state manifest could not hand this service over: the first cycle's checkpoint was written
     * without its decisions (field, 2026-11-04: "checkpoint was incomplete when taken: autobuilderService:
     * unresolvable -- currently in creation"), and a Continue from that point re-ran a fulfilled terminal.
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void runFirstCycle() {
        if (!firstCycleWhenReady) return;
        firstCycleWhenReady = false;
        runAutobuilderCycle();
    }

    /**
     * T4-DR: applies the structural repairs the loop already owns to the tree it was HANDED,
     * before the run spends a cycle on anything else.
     *
     * <p><b>Why this is not the merge hook's job.</b> Those repairs assert a property of the tree
     * — "a type that is asked for must be obtainable", "a type sits with the peers that name it" —
     * and a property of the tree is true or false whether or not this cycle wrote to it. A run
     * that inherits its tree starts with the property already false and may never merge at all:
     * {@code 2026-09-03_20-25-22} named its own unstartable tree in its goal text, rendered the
     * diagnosis eight times, and ran 44 cycles with zero merges, so the repair for that exact tree
     * was never entered. Measured over the whole corpus, that run and one pre-{@code T1-FX} run
     * are the only two whose finding the merge hook could never reach.
     *
     * <p><b>Only {@link StartMode#CONTINUE_LINEAGE}.</b> {@code NEW_PROJECT} clears the tree, so
     * there is nothing inherited to repair. {@code ADOPT_PROJECT} is a codebase the loop did not
     * write and has not yet been given a goal — rewriting someone else's source before anyone has
     * asked for work is not a repair, it is an uninvited edit, and {@code T4-CQ}'s cold read is
     * where an adopted tree's findings belong. {@code ASK} touches nothing by definition.
     */
    void repairInheritedTree(StartMode startedAs) {
        if (structuralTreeRepair == null || startedAs != StartMode.CONTINUE_LINEAGE) return;
        try {
            // The same derivation the cycle context uses, so the pass and the cycles that follow
            // it cannot disagree about which tree is the tree.
            String outputPath = fileService.resolveSecurePath("output").toString();
            log.info("T4-DR: continuing a lineage — checking the tree as found for structural "
                    + "findings the loop can already repair, before the first cycle.");
            if (stagedLineageRepair != null) stagedLineageRepair.repair();
            else structuralTreeRepair.repairTree(outputPath);
        } catch (Exception e) {
            // Best-effort, exactly as on the merge path: a repair that cannot run must never stop
            // a run from starting.
            log.warn("T4-DR: start-of-run tree repair could not run — {}", e.toString());
        }
    }

    /** T4-CQ: a goal arrived for an adopted project, so it may start working. */
    public void goalProvided() {
        if (awaitingGoal) {
            awaitingGoal = false;
            log.warn("T4-CQ: a goal was set — the adopted project starts on the next cycle.");
        }
    }

    /** Whether this run is adopted and still has nothing to work towards. */
    public boolean awaitingGoal() {
        return awaitingGoal;
    }

    /**
     * T4-DP slice 4: release a held run and start it in {@code requested}.
     *
     * <p>The counterpart to {@link StartMode#ASK}, which holds a run before anything on disk is
     * touched. Without a release the hold is a dead end and the only way out is a restart, which
     * defeats the point of holding rather than defaulting.
     *
     * <p>Deliberately does NOT run the first cycle itself: the scheduler picks the run up within a
     * tick, and a cycle can take minutes, which is not something to do on the caller's thread while
     * it waits for an answer.
     *
     * @return the decision that was acted on, or the refusal that stopped it
     */
    public StartModeService.Decision startNow(StartMode requested) throws IOException {
        // T4-MC: the run lock, like every other change to the run's state, so a release cannot interleave with a
        // pause, a rewind or an input that holds it. It was the object monitor, which nothing else took.
        lock.lock();
        try {
            return startNowLocked(requested);
        } finally {
            lock.unlock();
        }
    }

    private StartModeService.Decision startNowLocked(StartMode requested) throws IOException {
        if (startModeService == null) {
            return new StartModeService.Decision(false, requested, StartModeService.Situation.EMPTY,
                    "start modes are not enabled in this context");
        }
        if (!startRefused) {
            return new StartModeService.Decision(false, startModeService.mode(),
                    startModeService.situation(),
                    "this run has already started; a start mode is chosen once, so restart to change it");
        }
        startModeService.setMode(requested);
        StartModeService.Decision decision = startModeService.decide();
        if (!decision.allowed()) {
            log.warn("T4-DP: refusing to start in {} — {}", decision.mode(), decision.explanation());
            return decision;
        }
        performStart(decision);
        // Last, and only once the start actually succeeded: until this flips the scheduler stays
        // idle, which is what makes a refused or held run leave the disk alone.
        startRefused = false;
        log.warn("T4-DP: released by request — starting in {}", decision.mode());
        return decision;
    }

    /** Whether this run is holding, waiting to be told how to start. */
    public boolean held() {
        return startRefused;
    }

    /**
     * T4-EG: Continue is "continue with what we stopped" (user, 2026-11-04): the state the project stands at -- its tree,
     * goals, inputs, the loop's decisions and the context the next tick reads -- returned to in total, whatever it is: a
     * rewound state, one with a project brought in, a fulfilled goal. The point it stands at is the one a rewind would
     * restore, so Continue is that restore with the newest position as its target. Only leaving is taken back: a person's
     * stop is lifted, so a loop that was running runs on; a halt the loop reached itself stays as it was.
     *
     * <p>Not carried over, as for any rewind: the run's time and its allowance of rewinds, which are this run's own.
     */
    private void continueProject() {
        var standing = checkpointService != null
                ? checkpointService.standing() : Optional.<com.walpro.autobuilder.core.checkpoint.CheckpointRecord>empty();
        if (standing.isEmpty() || rewindService == null) {
            log.info("T4-EG: continuing with no point to return to -- the tree and goals as they are on disk.");
            return;
        }
        String at = standing.get().cycleId();
        var result = rewindService.rewindTo(at, com.walpro.autobuilder.core.checkpoint.CacheMode.FAITHFUL, "continue", at);
        if (!result.performed()) {
            log.warn("T4-EG: continuing from {} was refused ({}) -- the tree and goals as they are on disk.",
                    at, result.refusedBecause());
            return;
        }
        List<String> failures = new java.util.ArrayList<>(result.failures());
        restoreOwnDecisions(standing.get(), failures);
        CycleContextData restored = result.carriedContext();
        boolean stoppedByAPerson = restored != null && "user-pause".equals(restored.pausedReason());
        if (restored != null) context = stoppedByAPerson ? restored.withPausedReason(null) : restored;
        if (stoppedByAPerson) {
            systemPaused = false;
            pauseEventEmitted = false;
            endReportWrittenThisEpisode = false;
        }
        if (rootConvergenceTracker != null) rootConvergenceTracker.resyncAfterRewind();
        log.warn("T4-EG: continued from {} as it was left{}{}", at,
                stoppedByAPerson ? " -- the stop lifted" : systemPaused ? " -- halted, as it was" : "",
                failures.isEmpty() ? "" : "; " + failures);
    }

    /**
     * T4-EG: this service's own decisions, from the point. At boot a Continue runs inside this bean's creation
     * ({@code init} starts the first cycle), and the state manifest cannot hand over a bean that is still being created
     * (field, 2026-11-04: "autobuilderService: unresolvable -- currently in creation"), so the service took its pause
     * flags and streaks fresh and re-ran a fulfilled terminal. Restored here, and the rewind's reports about it are
     * dropped once what was restored equals what the point recorded.
     */
    private void restoreOwnDecisions(com.walpro.autobuilder.core.checkpoint.CheckpointRecord point, List<String> failures) {
        Object own = point.holders() == null ? null : point.holders().get(stateKey());
        if (own == null) return;
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode recorded = mapper.valueToTree(own);
        restoreState(recorded, mapper);
        // As values, not as JSON: the point writes a NaN score as the string "NaN", a fresh tree as a number.
        if (mapper.convertValue(recorded, Snapshot.class).equals(captureState())) {
            failures.removeIf(f -> f.startsWith("autobuilderService: unresolvable") || f.endsWith("holder:" + stateKey())
                    || f.endsWith("holder:autobuilderService"));
        }
    }

    /** The start actions themselves, shared by the boot path and the release. */
    private void performStart(StartModeService.Decision start) throws IOException {
        StartMode mode = start != null ? start.mode() : StartMode.NEW_PROJECT;
        if (start != null) {
            log.info("T4-DP: starting in {} ({}) — {}", mode, start.situation(), start.explanation());
        }

        // T4-DP: NEW_PROJECT is the only mode that may clear the tree, and ADOPT_PROJECT neither
        // clears it nor seeds over what someone else wrote. T4-EG: CONTINUE_LINEAGE is the project
        // exactly as it was left (continueProject).
        boolean treeCleared = false;
        if (mode == StartMode.CONTINUE_LINEAGE) {
            if (kernelPublisher != null && kernelPublisher.hasJournal()) {
                recoverJournal();
                new com.walpro.autobuilder.goal.ResumeRegrounding(goalPlannerService).reground("Resumed kernel lineage");
            } else {
                continueProject();
            }
        } else if (mode.discardsTheTree() && autobuilderConfig.isResetOnStart()) {
            log.warn("Autobuilder system reset triggered via config (AutobuilderService)");
            systemResetConfig.resetSystem();
            treeCleared = true;
        }

        // T4-DP slice 3: after the start has actually happened, never before — NEW_PROJECT clears
        // meta/, so a record written first would be deleted by the step it describes.
        if (start != null && startModeService != null) {
            startModeService.recordStart(start, treeCleared);
        }

        if (mode != StartMode.ADOPT_PROJECT) {
            seedCoordinator.seedFromFileIfNecessary();
        } else {
            log.info("T4-DP: ADOPT_PROJECT — not seeding a goal over a codebase the loop did not "
                    + "write. Read it with GET /autobuilder/cold-read and set one deliberately.");
        }

        fileService.ensureFolderExists("output");

        // T3-BT: seed build system skeleton into output/ before cycle 1 so that mvn compile
        // succeeds on the first invocation and BUILD_FIX is not injected at session start.
        if (kernelPublisher == null || !kernelPublisher.hasJournal()) {
            buildSystemBootstrap.seedBuildSystemIfNecessary();
        }
        if (kernelPublisher != null) {
            kernelPublisher.initialize(goalPlannerService.getRootGoal(), goalPlannerService.specification(),
                    goalPlannerService.getAllGoals());
        }
    }

    /**
     * T1-GC: a cycle could not prepare its context. Back off before the next attempt, doubling
     * per consecutive failure, and say so ONCE per escalation rather than once per tick.
     *
     * <p>The log line is the second half of the fix. The first failure already logged a full stack
     * from {@code CycleContextCoordinator}; repeating it 29,500 times told a reader nothing the
     * first one had not, and buried everything else in the run. Here the count and the wait are
     * what a reader needs, and they arrive at a rate that falls as the outage lengthens.
     */
    private void noteContextFailureAndBackOff() {
        consecutiveContextFailures++;
        long wait = Math.min(CONTEXT_BACKOFF_CAP_MS,
                CONTEXT_BACKOFF_FLOOR_MS << Math.min(consecutiveContextFailures - 1, 20));
        contextRetryNotBefore = clock.getAsLong() + wait;
        log.warn("T1-GC: aborting cycle — unable to prepare context ({} consecutive); "
                + "next attempt in {} ms", consecutiveContextFailures, wait);
    }

    /** T1-GC: a context was prepared, so whatever was wrong is over. */
    private void noteContextPrepared() {
        if (consecutiveContextFailures > 0) {
            log.info("T1-GC: context prepared again after {} failed attempt(s) — backoff cleared.",
                    consecutiveContextFailures);
        }
        consecutiveContextFailures = 0;
        contextRetryNotBefore = 0L;
    }

    @Scheduled(fixedDelayString = "${autobuilder.scheduler.inter-cycle-delay-ms:1000}")
    public void runAutobuilderCycle() {
        // T1-GC: skip the tick outright while a context-failure backoff is in force. Deliberately
        // BEFORE the lock and before any work: the point is to do nothing at all, including not
        // re-entering the code whose own ERROR line produced most of the 231 MB.
        if (contextRetryNotBefore > 0 && clock.getAsLong() < contextRetryNotBefore) {
            return;
        }
        lock.lock();
        try {
            runAutobuilderCycleLocked(false);
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-MC: a cycle someone asked for (REST {@code /evolve}, {@code /cycle}, {@code /reset}). It runs with the
     * scheduler off -- the scheduler switch stops cycles nobody asked for, not requested ones -- and under every
     * other guard the tick has: a held or goal-less start, a pending import, a pause, the open LLM breaker.
     *
     * @return whether a cycle ran; false when one of those guards held it back
     */
    public boolean runRequestedCycle() {
        lock.lock();
        try {
            long before = cyclesRun;
            runAutobuilderCycleLocked(true);
            return cyclesRun > before;
        } finally {
            lock.unlock();
        }
    }

    /**
     * T5-Q: true while a cycle is actively executing. RetentionPolicy consults this before
     * deleting filesystem entries to avoid racing a mid-cycle snapshot/mutation write.
     */
    public boolean isCycleInProgress() {
        return lock.isLocked();
    }

    /**
     * T1-FD: runs a REST-triggered goal-state mutation under the cycle lock so it cannot
     * interleave with a cycle's own goal transitions. Waits only briefly — a cycle holds the
     * lock for minutes and an http thread must not wait that out — then gives up: empty means
     * "not applied, a cycle is executing; retry". Reentrant from within a cycle. Being paused
     * is deliberately NOT a refusal condition: editing goals while the loop is paused is the
     * normal recovery workflow.
     */
    public <T> Optional<T> runExclusively(java.util.function.Supplier<T> action) {
        boolean acquired;
        try {
            acquired = lock.tryLock(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
        if (!acquired) return Optional.empty();
        try {
            return Optional.ofNullable(action.get());
        } finally {
            lock.unlock();
        }
    }

    /**
     * T5-BF follow-up: the single home for the {@code system_paused} behaviour event. Ten
     * producers can pause the loop but only three ever emitted the event (the 2026-07-16
     * afternoon halt via {@code empty-backlog-injection-limit} was invisible to the stream);
     * every pause path now funnels through here, and the guard makes it exactly one event
     * per pause episode regardless of how many producers and catch-alls see the same pause.
     */
    private void emitSystemPausedOnce(String cycleId, String reason, int consecutiveZeroWorkCycles) {
        if (pauseEventEmitted || behaviourLogger == null) {
            return;
        }
        pauseEventEmitted = true;
        behaviourLogger.systemPaused(cycleId, reason != null ? reason : "paused", consecutiveZeroWorkCycles);
    }

    /** T4-CD slice 2: one end report per pause episode, at the terminal the episode settled on. */
    private void writeEndReportOnce(CycleContextData ctx, String terminalReason) {
        if (endReportWrittenThisEpisode || runEndReportService == null) {
            return;
        }
        endReportWrittenThisEpisode = true;
        runEndReportService.write(ctx, terminalReason != null ? terminalReason : "paused");
        if (proposeStep != null) proposeStep.atRunEnd();
    }

    /**
     * T4-MC: the cycle boundary, so that reading the cycle's context changes nothing. An interrupted publication
     * is finished or rolled back and the goals the journal commits to are restored (T4-KJ, T4-KK); then a
     * current-subgoal pointer left on a goal that is no longer ACTIVE moves to the next active leaf (T1-EL), which
     * cascades and lost promotions can cause mid-run, so it is checked every cycle.
     */
    private GoalPlannerService.SubGoalRepair enterCycleBoundary() {
        openProjectJournal();
        if (kernelPublisher != null) {
            try {
                if (kernelPublisher.hasJournal()) recoverJournal();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("The project must recover its journal projections before cycling", e);
            }
        }
        return goalPlannerService.repairCurrentSubGoalIfStale();
    }

    /**
     * T4-KJ, T4-KK: finish or roll back an interrupted publication, publish the plan's goal definitions,
     * then restore the journal's goal view, which also brings back any goal a changed definition reopened.
     */
    private void recoverJournal() throws IOException {
        kernelPublisher.recover();
        goalPlannerService.publishGoalDefinitions();
        goalPlannerService.recoverJournalGoals();
    }

    /**
     * Opens the project journal once the root goal has a specification. Startup opens it too; this covers a goal
     * set after the start, and the opt-in journal without fenced publication, which opens only for an active root.
     */
    private void openProjectJournal() {
        GoalEntity root = goalPlannerService.getRootGoal();
        String specification = goalPlannerService.specification();
        if (projectKernel == null || root == null || specification == null || specification.isBlank()) return;
        if (kernelPublisher == null && root.getStatus() != GoalStatus.ACTIVE) return;
        try {
            projectKernel.open(root.getId(), specification, goalPlannerService.getAllGoals());
        } catch (IOException | RuntimeException e) {
            if (kernelPublisher != null) throw new IllegalStateException("Cannot initialize the publication journal", e);
            log.warn("Could not open the project kernel journal: {}", e.toString());
        }
    }

    private void runAutobuilderCycleLocked(boolean requested) {
        // T4-DP: the start was refused, so nothing on disk was confirmed. Cycling here would undo
        // the point of the refusal, which is that the tree is left exactly as it was found.
        // T4-CQ: adopted with no goal is the same restraint for a different reason — there is
        // nothing to work towards, and the planner's fallback would invent goals that do not exist.
        if (startRefused || awaitingGoal || importPending()) return;
        // T1-GO: a stop taken at once because the scheduler is off. The tick still fires with the scheduler
        // off (it returns further down) and would otherwise clear the halt on its way there.
        // Every path that resumes a run clears systemPaused, so the guard reads both.
        if (pausedWithoutScheduler != null && systemPaused) return;

        // T4-EL: a rewind the operator asked for while the previous cycle ran. Done here, at the
        // boundary, under the lock this tick already holds -- and then the tick ends, so the next one
        // starts from the restored state exactly as an immediate operator rewind would leave it.
        if (performQueuedOperatorRewind()) return;

        // T1-FL: a breaker-caused pause is a suspension, not a terminal. The breaker's timed
        // open (T1-FD) already encodes when the next attempt is allowed; once its cooldown
        // elapses the pause episode is over — otherwise the self-recovering breaker is frozen
        // into a permanent halt and a transient model outage kills the whole run. Only the
        // breaker's own pause reason resumes (permanent opens keep isOpen() true; user-pause
        // and exhaustion halts are untouched). The resume tick must NOT re-process the stale
        // cycleResultState: it was fully processed on the pause tick, before the breaker check.
        boolean resumedFromLlmBreakerPause = false;
        if (context != null && LLM_BREAKER_PAUSE_REASON.equals(context.pausedReason())
                && !llmCircuitBreaker.isOpen()) {
            log.info("LLM circuit breaker cooldown elapsed — resuming from the breaker pause (cycle {}).",
                    context.cycleName());
            context = context.withPausedReason(null);
            if (behaviourLogger != null) {
                behaviourLogger.systemResumed(context.cycleName(), "llm-circuit-breaker-cooldown-elapsed");
            }
            resumedFromLlmBreakerPause = true;
        }

        if (!resumedFromLlmBreakerPause && context != null && context.cycleResultState() != null) {
            if (com.walpro.autobuilder.core.lifecycle.DerivedFacts.systemPaused(context)) {
                if (!systemPaused) {
                    // T4-DQ: every honest halt funnels through here — convergence stall, exhaustion
                    // runaway, empty-backlog limit, root exhaustion. Ask ONCE, at the one place
                    // they all reach, whether there is a better path to go back to instead.
                    if (rewindBeforeHalting(context)) {
                        return;
                    }
                    systemPaused = true;
                    log.info("System is paused (cycle {}). Skipping run.", context.cycleName());
                    // Catch-all for pause reasons raised outside this method (REST user-pause,
                    // recorded-state twins) — the guard suppresses it when a producer already
                    // emitted at raise time.
                    emitSystemPausedOnce(context.cycleName(), context.pausedReason(), 0);
                    // T4-DQ slice 4: the run is ending. If it explored more than one path, end it
                    // on the one that got FURTHEST rather than the one it happened to be on when
                    // the brake fired. This runs before preserve deliberately, so the state left
                    // on disk — which a T4-CD resume continues from — is the best explored one.
                    // T4-CA already picks the best TREE to ship; nothing picked the best state to
                    // carry on from, so a run that backed out of a good path and ground on a worse
                    // one handed its successor the worse one.
                    // T4-DQ slice 4: the run is ending honestly, so settle it on the path that
                    // got furthest. The rewind policy does the same when exploration runs out
                    // mid-run, which is the only chance a deadline-killed run gets; this covers
                    // the halts, and both are one-shot so they cannot fight each other.
                    // One-shot, shared with the rewind policy's own settle (see settleAtHalt): an
                    // unguarded adoption here re-adopted on every tick, because the adoption's rewind
                    // un-pauses the loop and the next tick halts again.
                    if (rewindPolicy != null) {
                        rewindPolicy.settleAtHalt(context.cycleName());
                    } else if (branchExplorer != null) {
                        branchExplorer.sealCurrent(context.cycleName());
                        log.info("T4-DQ: paths explored this run — {}", branchExplorer.readout());
                        branchExplorer.adoptMostAdvanced(context.cycleName());
                    }
                    // T4-CA: the run just reached an in-process terminal — preserve the best
                    // verified snapshot BEFORE the JVM idles (an external watcher may kill it).
                    if (preservedArtifactService != null) {
                        preservedArtifactService.preserve(context);
                    }
                    // T4-CD slice 2: end report AFTER preserve so the provenance on disk is this
                    // episode's own (the writer's haltCycle guard rejects a parent run's file).
                    writeEndReportOnce(context, context.pausedReason());
                    pointOutsideACycle("the loop halted (" + context.pausedReason() + ")");
                }
                return;
            }

            // T2-D (redesigned 2026-06-11): the analysis agent's completion belief is a fact
            // about the CURRENT SUBGOAL, not the root — pausing the whole system on it halted a
            // healthy run at 60% spec coverage over a leaf that was indeed done ("Create Member
            // entity", Member.java on disk, 12 goals still ACTIVE). Verify the belief against
            // the output instead: confirmed → promote that subgoal; unconfirmed → drop the
            // belief and keep cycling. Root-scoped completion stays with T2-DR/GOAL_FULFILLED.
            if (context.hasStrongRequest(BasicSignals.POTENTIALLY_COMPLETE, 0.50)) {
                String pcSubGoalId = context.currentSubGoalId();
                context = context.consumeRequest(BasicSignals.POTENTIALLY_COMPLETE);
                Map<Integer, Boolean> pcVerified = criteriaVerificationService != null && pcSubGoalId != null
                        ? criteriaVerificationService.verifyAndRecord(context, pcSubGoalId)
                        : Map.<Integer, Boolean>of();
                if (!pcVerified.isEmpty() && pcVerified.values().stream().allMatch(Boolean::booleanValue)) {
                    log.info("POTENTIALLY_COMPLETE confirmed by output verification ({} criteria) — promoting subgoal {} to FULFILLED.",
                            pcVerified.size(), pcSubGoalId);
                    bankVerifiedCriteria(pcSubGoalId, context, pcVerified);
                    goalPlannerService.applyGoalProgress(pcSubGoalId, GoalProgressState.FULFILLED,
                            "analysis completion belief confirmed by output verification");
                } else {
                    log.info("POTENTIALLY_COMPLETE not confirmed by output verification (subGoalId={}, verified={}) — continuing.",
                            pcSubGoalId, pcVerified);
                    if (!pcVerified.isEmpty() && pcSubGoalId != null) {
                        bankVerifiedCriteria(pcSubGoalId, context, pcVerified);
                    }
                }
            }

            switch (context.cycleResultState()) {
                case GOAL_FULFILLED -> {
                    if (!systemPaused) {
                        systemPaused = true;
                        log.info("Goal fulfilled. Pausing Autobuilder.");
                        // T5-BF: the happy-path halt leaves the same terminal marker in the
                        // behaviour stream as every other pause (fulfilled runs carry no
                        // pausedReason, so the post-cycle catch-all cannot see this one).
                        emitSystemPausedOnce(context.cycleName(), GOAL_FULFILLED_REASON, 0);
                        // T4-CA (2026-07-24): the fulfilled terminal is an in-process halt too, so
                        // preserve the best verified snapshot here as well — the generic pause
                        // branch above (DerivedFacts.systemPaused) does this, but a fulfilled run
                        // carries no pausedReason and never enters it. Without this a successful
                        // lineage leaves no restorable artifact and no artifact_preserved record,
                        // the one in-process terminal missing from T4-CA's coverage.
                        if (preservedArtifactService != null) {
                            preservedArtifactService.preserve(context);
                        }
                        // T4-CD slice 2: a fulfilled terminal writes its end report too — the
                        // lineage's self-description says it finished, not just how it failed.
                        // AFTER preserve so the provenance on disk is this episode's own.
                        writeEndReportOnce(context, GOAL_FULFILLED_REASON);
                        pointOutsideACycle("the goal is fulfilled");
                    }
                    return;
                }
                case SUBGOAL_EXHAUSTED -> {
                    String subGoalId = context.currentSubGoalId();

                    // T1-AR Fix 2: a subgoal that produced a successful merge in the just-completed
                    // cycle must not be given up. Clear the exhaustion signal and continue.
                    // T1-BY: cap suppression at MAX_SUPPRESSED_EVICTIONS to prevent a plateau-merging
                    // subgoal from becoming immortal. After the cap is hit, allow eviction to proceed.
                    if (context.merged()) {
                        int suppressedCount = goalPlannerService.getGoalMetadataInt(subGoalId, "consecutiveSuppressedEvictions");
                        if (suppressedCount < MAX_SUPPRESSED_EVICTIONS) {
                            log.info("SUBGOAL_EXHAUSTED but merge occurred — suppressing eviction (count={}/{}) for subGoalId={}.",
                                    suppressedCount + 1, MAX_SUPPRESSED_EVICTIONS, subGoalId);
                            goalPlannerService.incrementGoalMetadataInt(subGoalId, "consecutiveSuppressedEvictions");
                            context = context.consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED);
                            break;
                        }
                        log.warn("SUBGOAL_EXHAUSTED + merge occurred but suppression cap reached ({}/{}) — allowing eviction for subGoalId={}.",
                                suppressedCount, MAX_SUPPRESSED_EVICTIONS, subGoalId);
                    }

                    // T1-AR Fix 1: when all subgoals are already given up (currentSubGoalId=null),
                    // applyGoalProgress(null, GIVEN_UP) is a no-op. Halt immediately instead of
                    // looping through recovery cycles that produce no useful work.
                    if (subGoalId == null) {
                        log.error("SUBGOAL_EXHAUSTED with null currentSubGoalId — no subgoal to recover. Halting system.");
                        context = context
                                .withGoalExhaustedReason("null-subgoal-halt")
                                .withPausedReason("null-subgoal-halt");
                        return;
                    }

                    // T1-CF: if all acceptance criteria are already cumulatively satisfied, the
                    // subgoal is done — evolution simply ran out of new diffs to generate. Promote
                    // to FULFILLED rather than abandoning work that is provably complete.
                    if (goalPlannerService.areCriteriaCumulativelySatisfied(subGoalId)) {
                        log.info("SUBGOAL_EXHAUSTED but all criteria met — promoting to FULFILLED instead of GIVEN_UP (subGoalId={}).", subGoalId);
                        consecutiveStagnatingCyclesWithoutMerge = 0;
                        lastEvaluatedScore = Double.NaN;
                        context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
                        goalPlannerService.applyGoalProgress(subGoalId, GoalProgressState.FULFILLED,
                                "exhausted but all criteria cumulatively satisfied");
                        context = context
                                .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                .consumeRequest(BasicSignals.STAGNATION)
                                .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                .withStagnationCircuitBreakerActive(false)
                                .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                        break;
                    }

                    // T4-BP step 3 (promoting direction): before giving up, verify the criteria
                    // against the actual output files. Work frequently lands under SIBLING
                    // subgoals (a controller merge implements several endpoints at once), so this
                    // subgoal's own attempts all look like no-progress and its criteria are never
                    // banked — observed 2026-06-11 22:11: POST /loans/{id}/return given up with
                    // "unmet criteria [1,2,3]" while the endpoint sat implemented on disk, taking
                    // the root to GIVEN_UP over finished work. A banked observation (above) is cheap
                    // and checked first; this is one focused LLM pass, only on the give-up edge.
                    Map<Integer, Boolean> verified = criteriaVerificationService != null
                            ? criteriaVerificationService.verifyAndRecord(context, subGoalId)
                            : Map.<Integer, Boolean>of();
                    if (!verified.isEmpty() && verified.values().stream().allMatch(Boolean::booleanValue)) {
                        log.info("SUBGOAL_EXHAUSTED but output verification passed all {} criteria — promoting to FULFILLED instead of GIVEN_UP (subGoalId={}).",
                                verified.size(), subGoalId);
                        bankVerifiedCriteria(subGoalId, context, verified);
                        consecutiveStagnatingCyclesWithoutMerge = 0;
                        lastEvaluatedScore = Double.NaN;
                        context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
                        goalPlannerService.applyGoalProgress(subGoalId, GoalProgressState.FULFILLED,
                                "exhausted but output verification confirmed all acceptance criteria");
                        context = context
                                .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                .consumeRequest(BasicSignals.STAGNATION)
                                .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                .withStagnationCircuitBreakerActive(false)
                                .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                        break;
                    }
                    if (!verified.isEmpty()) {
                        // Partial pass: bank what the verification proved so T2-DR and any later
                        // check see the real coverage instead of an empty ledger.
                        bankVerifiedCriteria(subGoalId, context, verified);

                        // T4-BP consumer #4: a true partial pass (some ✓, some ✗) is an exact
                        // diagnosis of what is still missing — convert the unmet criteria into one
                        // focused follow-up subgoal instead of carrying a known diagnosis to the
                        // root ledger as a GIVEN_UP blocker (observed 2026-06-12 14:45 run: root
                        // GIVEN_UP over one subgoal whose unmet residue the verifier had already
                        // named). The exhaustion counter still increments — the runaway brake
                        // must see re-scopes the same as give-ups; at the cap the give-up wins.
                        boolean truePartial = verified.containsValue(true) && verified.containsValue(false);
                        if (truePartial
                                && consecutiveSubgoalExhaustionsWithoutMerge + 1 < maxConsecutiveSubgoalExhaustionsWithoutMerge) {
                            java.util.List<String> unmet = unmetCriteriaTexts(context, verified);
                            var residueId = goalPlannerService.rescopeResidueSubGoal(subGoalId, unmet);
                            if (residueId.isPresent()) {
                                consecutiveSubgoalExhaustionsWithoutMerge++;
                                consecutiveStagnatingCyclesWithoutMerge = 0;
                                lastEvaluatedScore = Double.NaN;
                                context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU)
                                        .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                        .consumeRequest(BasicSignals.STAGNATION)
                                        .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                        .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                        .withStagnationCircuitBreakerActive(false)
                                        .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                                break;
                            }
                        }
                    }

                    // T2-EI slice 1b: earned per-leaf retry budget. Before giving up a REQUIRED
                    // subgoal, grant it fresh attempts — reset its stagnation state (incl. the
                    // cumulativeStagnatingCycles history that would otherwise re-fire exhaustion
                    // Rule D next cycle) and keep it current. The model is stochastic; a fresh
                    // attempt has a real chance (the reliability batch showed identical configs
                    // fulfilling or dying on variance). The budget is one attempt per currently-
                    // unmet criterion (floor 1) — relative to the item's remaining declared scope,
                    // not a constant. EXTRA-origin subgoals skip this (absorbed at closure anyway).
                    if (subGoalId != null
                            && !goalPlannerService.isExtraOriginSubgoal(subGoalId)) {
                        int budget = goalPlannerService.countUnmetCriteria(subGoalId);
                        int used = subgoalRetryCount.merge(subGoalId, 1, Integer::sum);
                        if (used <= budget) {
                            goalPlannerService.resetGoalMetadataInt(subGoalId, "cumulativeStagnatingCycles");
                            consecutiveStagnatingCyclesWithoutMerge = 0;
                            lastEvaluatedScore = Double.NaN;
                            context = context.withPlateauCycles(0)
                                    .consumeRequest(BasicSignals.SCORE_PLATEAU)
                                    .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                    .consumeRequest(BasicSignals.STAGNATION)
                                    .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                    .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                    .withStagnationCircuitBreakerActive(false)
                                    .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                            log.warn("T2-EI slice 1b: required subgoal {} exhausted — retry {}/{} (budget = unmet criteria; reset stagnation, not giving up)",
                                    subGoalId, used, budget);
                            break;
                        }
                        log.warn("T2-EI slice 1b: required subgoal {} exhausted its retry budget ({}/{}, budget = unmet criteria) — giving up",
                                subGoalId, used, budget);
                    }

                    // T2-EJ: retries are spent (the block above fell through) and the subgoal is
                    // about to be given up. If verification graded >= 2 distinct criteria unmet,
                    // divide it into per-criterion subgoals — each gets its own retry budget and
                    // banks progress independently. Observation-based: an empty verification map
                    // divides nothing. Counts toward the exhaustion runaway brake exactly like
                    // the T4-BP-4 residue path — at the cap the give-up wins. EXTRA-origin
                    // subgoals are not divided (absorbed at closure anyway).
                    if (consecutiveSubgoalExhaustionsWithoutMerge + 1 < maxConsecutiveSubgoalExhaustionsWithoutMerge
                            && !goalPlannerService.isExtraOriginSubgoal(subGoalId)) {
                        java.util.List<String> unmet = unmetCriteriaTexts(context, verified);
                        java.util.List<String> childIds = goalPlannerService.divideExhaustedSubGoal(subGoalId, unmet);
                        if (!childIds.isEmpty()) {
                            consecutiveSubgoalExhaustionsWithoutMerge++;
                            consecutiveStagnatingCyclesWithoutMerge = 0;
                            lastEvaluatedScore = Double.NaN;
                            log.warn("T2-EJ: divided exhausted subgoal {} into {} per-criterion subgoals instead of giving up",
                                    subGoalId, childIds.size());
                            context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU)
                                    .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                    .consumeRequest(BasicSignals.STAGNATION)
                                    .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                    .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                    .withStagnationCircuitBreakerActive(false)
                                    .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                            break;
                        }
                    }

                    consecutiveSubgoalExhaustionsWithoutMerge++;
                    consecutiveStagnatingCyclesWithoutMerge = 0;
                    lastEvaluatedScore = Double.NaN;
                    context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
                    log.warn("Subgoal exhausted (subGoalId={}, consecutiveWithoutMerge={}/{}). Marking GIVEN_UP and recovering.",
                            subGoalId, consecutiveSubgoalExhaustionsWithoutMerge, maxConsecutiveSubgoalExhaustionsWithoutMerge);

                    goalPlannerService.applyGoalProgress(subGoalId, GoalProgressState.GIVEN_UP,
                            "exhausted after " + consecutiveSubgoalExhaustionsWithoutMerge + " cycles without merge");

                    // T2-AL: if a strict majority of siblings are GIVEN_UP with no completions,
                    // give up on the parent branch entirely rather than replanning more siblings.
                    goalPlannerService.exhaustParentIfStuck(subGoalId, minExhaustedChildrenFloor);

                    if (consecutiveSubgoalExhaustionsWithoutMerge >= maxConsecutiveSubgoalExhaustionsWithoutMerge) {
                        log.error("Exhaustion runaway detected: {} consecutive subgoal exhaustions without a merge. Escalating to root exhaustion — manual input required.",
                                consecutiveSubgoalExhaustionsWithoutMerge);
                        if (stuckLayer != null) {
                            stuckLayer.report(com.walpro.autobuilder.core.stuck.StuckObservation.Source.EXHAUSTION,
                                    consecutiveSubgoalExhaustionsWithoutMerge + " subgoals in a row were given up without a merge",
                                    java.util.List.of());
                        }
                        // Emit GOAL_EXHAUSTED + SYSTEM_PAUSED signals; the cycle continues normally
                        // so deriveCycleResult picks up GOAL_EXHAUSTED → next scheduled run halts.
                        context = context
                                .withGoalExhaustedReason("exhaustion-runaway")
                                .withPausedReason("exhaustion-runaway");
                    } else {
                        context = context
                                .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                                .consumeRequest(BasicSignals.STAGNATION)
                                .consumeRequest(BasicSignals.REPETITION_DETECTED)
                                .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                                .withStagnationCircuitBreakerActive(false)
                                .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                        if (!context.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 0.50)) {
                            context = context.issueRequest(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "exhaustion-recovery", ChannelRequest.horizonFromDecay(1.0, 0.20)));
                        }
                    }
                }
                case GOAL_EXHAUSTED -> {
                    String rootGoalId = context.currentGoalId();
                    // T1-DJ: defensive regression check — deriveCycleResult should have returned
                    // GOAL_FULFILLED for a COMPLETED root; reaching here with COMPLETED status
                    // means the guard was bypassed.
                    GoalEntity rootGoal = goalPlannerService.getRootGoal();
                    if (rootGoal != null && rootGoal.getStatus() == GoalStatus.COMPLETED) {
                        log.warn("T1-DJ: GOAL_EXHAUSTED handler reached with COMPLETED root (goalId={}) — " +
                                "deriveCycleResult should have returned GOAL_FULFILLED. Possible regression.", rootGoalId);
                        if (behaviourLogger != null) {
                            behaviourLogger.guardViolated(context.cycleName(), "T1-DJ",
                                    "GOAL_EXHAUSTED handler reached with COMPLETED root goalId=" + rootGoalId);
                        }
                    }
                    log.warn("Root goal exhausted (goalId={}). Pausing — manual input required.", rootGoalId);
                    context = context.withPausedReason("root-exhaustion");
                    return;
                }
                case STAGNATING -> {
                    // T2-AA: track cumulative stagnation per subgoal for pre-emptive exhaustion.
                    if (context.currentSubGoalId() != null) {
                        goalPlannerService.incrementGoalMetadataInt(context.currentSubGoalId(), "cumulativeStagnatingCycles");
                    }
                    // T1-AH: stagnation circuit breaker — count stagnating cycles without a merge.
                    // T1-BU: do not count null-subgoal stagnation cycles — with no active subgoal
                    // no agent can produce a merge, so this is a structural wait state (T1-AD
                    // recovery gap), not a stuck subgoal. Counting it would re-activate the breaker
                    // and permanently block the T1-AD null-subgoal re-plan.
                    if (context.currentSubGoalId() == null) {
                        log.debug("Cycle result STAGNATING with no active subgoal — skipping circuit-breaker count.");
                        break;
                    }
                    consecutiveStagnatingCyclesWithoutMerge++;
                    log.warn("Cycle result STAGNATING (consecutiveWithoutMerge={}/{}).",
                            consecutiveStagnatingCyclesWithoutMerge, STAGNATION_PAUSE_THRESHOLD);

                    if (consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_PAUSE_THRESHOLD) {
                        // T2-EO: verify-before-pause at the stagnation-runaway edge — the third
                        // pause edge, and the only one that halted WITHOUT asking "is the stuck
                        // work actually done?" (T4-I and T1-EI both already run this rescue).
                        // The recorded shape: structure-described subgoals whose structure
                        // already exists on disk —
                        // evolution emits cosmetic diffs, evaluation rejects them as
                        // no-meaningful-change, nothing merges, and the run halts over work that
                        // verification would confirm as complete. Conservative by construction:
                        // the rescue promotes only on an all-criteria-pass result and abstains on
                        // empty/failed verification, so an honest stall still pauses.
                        var verify = goalPlannerService.verifyAndPromoteBeforePause(context);
                        if (verify.madeProgress()) {
                            log.info("T2-EO: verify-before-pause broke the stagnation runaway (rootCompleted={}, promoted={}) — not halting.",
                                    verify.rootCompleted(), verify.promoted());
                            consecutiveStagnatingCyclesWithoutMerge = 0;
                            context = context.withStagnationCircuitBreakerActive(false);
                            break;
                        }
                        // T2-EQ: same last question as the convergence-stall edge — can the build
                        // tool package this artifact? One home, both halt edges.
                        if (preHaltPackagingCheck != null
                                && preHaltPackagingCheck.rescueIfNotPackageable(context.cycleName())) {
                            log.info("T2-EQ: the artifact does not package — repair work item injected at the stagnation-runaway edge; not halting.");
                            consecutiveStagnatingCyclesWithoutMerge = 0;
                            context = context.withStagnationCircuitBreakerActive(false);
                            break;
                        }
                        log.error("Stagnation runaway: {} consecutive stagnating cycles without a merge; verify-before-pause found nothing to promote. Pausing — manual input required.",
                                consecutiveStagnatingCyclesWithoutMerge);
                        context = context
                                .withStagnationCircuitBreakerActive(true)
                                .withPausedReason("stagnation-runaway");
                        return;
                    }

                    if (consecutiveStagnatingCyclesWithoutMerge >= STAGNATION_BREAKER_THRESHOLD) {
                        log.warn("Stagnation circuit breaker activated (consecutiveWithoutMerge={}). Suppressing REPLAN_REQUESTED from interpretation; planner in prune-only mode.",
                                consecutiveStagnatingCyclesWithoutMerge);
                        context = context.withStagnationCircuitBreakerActive(true);
                    }

                    if (!context.hasStrongRequest(BasicSignals.REPLAN_REQUESTED, 0.50)) {
                        context = context.issueRequest(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "stagnation-recovery", ChannelRequest.horizonFromDecay(1.0, 0.20)));
                    }
                    context = context.issueRequest(ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "stagnation-recovery", ChannelRequest.horizonFromDecay(1.0, 0.10)));
                }
                case CONTINUE -> {
                    // next scheduled run
                }
            }
        }

        systemPaused = false;
        pauseEventEmitted = false;
        endReportWrittenThisEpisode = false;

        if (llmCircuitBreaker.isOpen()) {
            String reason = llmCircuitBreaker.pauseReason();
            log.error("LLM circuit breaker is open ({}). Pausing autobuilder.", reason);
            context = (context != null ? context : CycleContextData.builder().build())
                    .withPausedReason(LLM_BREAKER_PAUSE_REASON);
            return;
        }

        if (!schedulerEnabled && !requested) {
            // Once: the tick fires every inter-cycle delay (1 ms under the fast profile), and a line per tick wrote
            // 1.3 million of them in one writing-only run (2026-10-27).
            if (!schedulerDisabledNoted) {
                log.warn("Autobuilder scheduler disabled via configuration (autobuilder.scheduler.enabled=false)");
                schedulerDisabledNoted = true;
            }
            return;
        }

        GoalPlannerService.SubGoalRepair repair = enterCycleBoundary();
        Optional<CycleContextData> initialContext = contextCoordinator.prepareRuntimeContext(context);
        if (repair != null && behaviourLogger != null) {
            behaviourLogger.currentSubgoalRepaired(initialContext.map(CycleContextData::cycleName).orElse(null),
                    repair.oldId(), repair.newId(), repair.reason());
        }
        if (initialContext.isEmpty()) {
            noteContextFailureAndBackOff();
            return;
        }
        noteContextPrepared();

        cyclesRun++;
        context = cycleExecutor.runCycle(initialContext.get());

        // T2-CC: evolution declared #NoDiff — the LLM's #NoDiff response is an explicit assertion
        // that the current output already satisfies all criteria for the subgoal. Promote directly
        // to FULFILLED without requiring criteriaPassStatus (which is only written by evaluation and
        // would be absent when the implementation arrived via a prior subgoal's deferred merge).
        context = promoteOnNoDiffOrRefuse(context);

        // T1-EB: build-blocked deadlock breaker. When no agent runs and no mutation is proposed
        // while BUILD_BROKEN is active, increment a counter. Halt once the limit is reached.
        // "Zero work" = nothing merged, no mutation proposed, and no agent produced an outcome.
        if (DerivedFacts.buildBroken(context)) {
            boolean anyAgentRan = context.evolutionOutcome() != null
                    || context.evaluationOutcome() != null
                    || context.plannerOutcome() != null
                    || context.analysisOutcome() != null;
            boolean zeroWork = !context.merged()
                    && context.mutationState() == null
                    && !context.rolledBackThisCycle()
                    && !anyAgentRan;
            if (zeroWork) {
                consecutiveZeroWorkCycles++;
                log.warn("T1-EB: zero-work cycle with BUILD_BROKEN active (consecutiveZeroWorkCycles={}/{})",
                        consecutiveZeroWorkCycles, zeroWorkDeadlockLimit);
                if (consecutiveZeroWorkCycles >= zeroWorkDeadlockLimit) {
                    log.error("T1-EB: build-blocked deadlock — {} consecutive zero-work cycles. Pausing — manual intervention required.",
                            consecutiveZeroWorkCycles);
                    emitSystemPausedOnce(context.cycleName(), "build-blocked-deadlock", consecutiveZeroWorkCycles);
                    context = context
                            .withGoalExhaustedReason("build-blocked-deadlock")
                            .withPausedReason("build-blocked-deadlock");
                }
            } else {
                consecutiveZeroWorkCycles = 0;
            }
        } else {
            consecutiveZeroWorkCycles = 0;
        }

        // T1-EI: planner-output-truncated backstop. When the planner emitted proposals that
        // were all dedup-blocked (skipped > 0, injected == 0) and no merge occurred, the
        // session is in the rehabilitation spiral. After N such cycles, pause for review.
        boolean plannerEmptyOutput = context.plannerOutcome() != null
                && context.plannerOutcome().updated()
                && context.skippedGoals() != null
                && !context.skippedGoals().isEmpty()
                && !context.merged();
        if (plannerEmptyOutput) {
            consecutivePlannerEmptyOutputCycles++;
            log.warn("T1-EI: planner-empty-output cycle (consecutive={}/{})",
                    consecutivePlannerEmptyOutputCycles, plannerEmptyOutputLimit);
            if (consecutivePlannerEmptyOutputCycles >= plannerEmptyOutputLimit) {
                // T2-EH: verify-before-pause — same discipline as the T4-I brake. The planner-empty
                // spiral also abandons a possibly-near-complete artifact unverified; re-verify the
                // active subgoals against the current code and try root completion before halting.
                var verify = goalPlannerService.verifyAndPromoteBeforePause(context);
                if (verify.madeProgress()) {
                    log.info("T2-EH: verify-before-pause broke the planner-empty stall (rootCompleted={}, promoted={}) — not halting.",
                            verify.rootCompleted(), verify.promoted());
                    consecutivePlannerEmptyOutputCycles = 0;
                } else {
                    log.error("T1-EI: planner-output truncation — {} consecutive empty-output cycles; verify-before-pause found nothing to promote. Pausing for review.",
                            consecutivePlannerEmptyOutputCycles);
                    emitSystemPausedOnce(context.cycleName(),
                            "planner-output-truncated", consecutivePlannerEmptyOutputCycles);
                    context = context
                            .withGoalExhaustedReason("planner-output-truncated")
                            .withPausedReason("planner-output-truncated");
                }
            }
        } else if (context.merged() || (context.plannerOutcome() != null && context.skippedGoals() == null)) {
            consecutivePlannerEmptyOutputCycles = 0;
        }

        // T6-U: the root would have closed but for a requirement no kept test answers. The tests are frozen, so nothing
        // the run does can lift the refusal; halt honestly now rather than refuse it every cycle to the deadline
        // (field112: 31 to 77 refusals per receiver-questions run).
        Optional<String> unanswerable = goalPlannerService.unanswerableAtClosure();
        if (unanswerable.isPresent() && context.goalExhaustedReason() == null) {
            log.error("T6-U: the root cannot close in this run -- {}. Pausing for review.", unanswerable.get());
            emitSystemPausedOnce(context.cycleName(), UNANSWERABLE_HALT, 1);
            context = context.withGoalExhaustedReason(UNANSWERABLE_HALT).withPausedReason(UNANSWERABLE_HALT);
        }

        // T4-EU: a closure refusal came back after everything that could be asked of it was asked. The next
        // cycle would hear the same words; the run pauses with the diagnosis request as the reason.
        if (stuckLayer != null) {
            Optional<String> unresolved = stuckLayer.takePauseRequest();
            if (unresolved.isPresent() && context.pausedReason() == null && context.goalExhaustedReason() == null) {
                log.error("T4-EU: a diagnosis ended without a fix and the refusal returned. Pausing for review -- the"
                        + " request and what was read are in the log above and in {}.",
                        com.walpro.autobuilder.core.stuck.StuckLayer.LEDGER_PATH);
                emitSystemPausedOnce(context.cycleName(), unresolved.get(), 1);
                context = context.withPausedReason(unresolved.get());
            }
        }

        // T4-I (root-scoped slice): convergence brake — activity without convergence. Unlike the
        // counters above, a merge alone does NOT reset this; only a new completed-with-merge
        // subgoal (root progress the planner can't fake by re-decomposing) does.
        context = rootConvergenceTracker.track(context);

        // T4-DQ slice 3: the brake has judged that this run is grinding and its only answer, until
        // now, was to end the run. Ending it is the LAST answer, not the only one — a point where
        // work was still landing is on disk, because the loop snapshots the tree every cycle. Back
        // out to it and take a different path instead.
        //
        // Sited HERE rather than inside the brake on purpose: the brake's job is to judge whether
        // the run is still landing work, and what to do about a halt belongs to the thing that
        // owns the cycle. The rest of the post-cycle tail describes the path just abandoned —
        // stagnation counters, plateau tracking, consolidation over a tree that has moved — so the
        // cycle ends here and the next tick rebuilds its context from the restored state.
        //
        // Measured on the runs this exists for: 2026-09-01_23-11-25 landed nothing for 42 of its
        // 53 cycles and 2026-08-31_05-47-22 for 60 of 65; both shipped 5/23.
        // T4-DQ slice 3, mid-run: a full window with nothing landing. This is the only moment a
        // deadline-killed run ever gets — a SIGTERM runs no terminal code — and 55 of 115 recorded
        // runs die that way. The halt cases are handled where they all converge, at the pause
        // transition in this same class.
        if (rewindIfGrinding(context)) {
            return;
        }

        // T4-AJ Part B: catch-up consolidation of equivalent goals. Triggers well before the
        // brake (stagnation streak / ACTIVE-leaf bloat), so folding duplicates gets a chance to
        // restore convergence; no-ops when the cycle already carries a halt signal.
        goalConsolidationService.maybeConsolidate(context);

        context = trackScorePlateau(context);

        // T2-CD: update consecutive same-fingerprint counter
        if (context.merged()) {
            consecutiveSameFingerprintCycles = 0;
        } else if (context.hasOpenRequest(BasicSignals.REPETITION_DETECTED)) {
            consecutiveSameFingerprintCycles++;
        } else if (DerivedFacts.evolutionFingerprintChanged(context)) {
            consecutiveSameFingerprintCycles = 0;
        }

        // T2-CD: fingerprint-repeat FULFILLED inference for criteria-less subgoals
        if (!context.merged() && consecutiveSameFingerprintCycles >= SAME_FINGERPRINT_FULFILLED_THRESHOLD) {
            String cdSubGoalId = context.currentSubGoalId();
            java.util.List<String> cdCriteria = context.currentSubGoalCriteria();
            boolean criteriaLess = (cdCriteria == null || cdCriteria.isEmpty());
            if (cdSubGoalId != null && criteriaLess) {
                var snap = orchestrationSnapshotService.fetchLatestSnapshot(context.currentGoalId(), cdSubGoalId, 5);
                // T4-CJ slice 2: the graph accumulates across a lineage and the snapshot's anchor
                // is time-ordered, so on a resumed run this score can belong to a PREVIOUS run's
                // attempt. Promoting a subgoal to FULFILLED is a completion decision and must rest
                // on THIS run's own evidence — a prior run's score is context, never proof.
                boolean anchoredInThisRun = isThisRunsEvidence(snap, runIdentityService.runId());
                if (snap != null && !anchoredInThisRun) {
                    log.info("T4-CJ: skipping T2-CD fingerprint-repeat promotion for {} — newest attempt "
                                    + "belongs to run {} , not this run ({}).",
                            cdSubGoalId, snap.attemptRunId(), runIdentityService.runId());
                }
                Double scoreNow = anchoredInThisRun ? snap.evalScoreNow() : null;
                Double scoreBefore = anchoredInThisRun ? snap.evalScoreBefore() : null;
                if (scoreNow != null && scoreNow >= 0.75
                        && (scoreBefore == null || scoreNow >= scoreBefore - 0.05)) {
                    log.info("{} consecutive same-fingerprint cycles + stable score ({}) — promoting criteria-less subgoal to FULFILLED (subGoalId={}).",
                            consecutiveSameFingerprintCycles, scoreNow, cdSubGoalId);
                    consecutiveSameFingerprintCycles = 0;
                    consecutiveStagnatingCyclesWithoutMerge = 0;
                    lastEvaluatedScore = Double.NaN;
                    context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
                    String cdResolution = String.format(java.util.Locale.ROOT,
                            "fingerprint-repeat FULFILLED: criteria-less subgoal with stable score=%.2f over %d cycles (T2-CD)",
                            scoreNow, consecutiveSameFingerprintCycles);
                    goalPlannerService.applyGoalProgress(cdSubGoalId, GoalProgressState.FULFILLED, cdResolution);
                    context = context
                            .consumeRequest(BasicSignals.REPETITION_DETECTED)
                            .consumeRequest(BasicSignals.STAGNATION)
                            .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                            .withStagnationCircuitBreakerActive(false)
                            .withGoalProgress(GoalProgressState.NOT_EVALUATED);
                } else {
                    log.info("{} consecutive same-fingerprint cycles but score insufficient (scoreNow={}) — continuing (subGoalId={}).",
                            consecutiveSameFingerprintCycles, scoreNow, cdSubGoalId);
                }
            }
        }

        if (context.merged()) {
            consecutiveSubgoalExhaustionsWithoutMerge = 0;
            subgoalRetryCount.clear(); // T2-EI slice 1b: a merge means progress — refresh retry budgets
            consecutiveStagnatingCyclesWithoutMerge = 0;
            consecutiveSameFingerprintCycles = 0;
            consecutiveZeroWorkCycles = 0;
            consecutivePlannerEmptyOutputCycles = 0;
            if (context.stagnationCircuitBreakerActive()) {
                log.info("Merge detected — resetting stagnation circuit breaker.");
                context = context.withStagnationCircuitBreakerActive(false);
            }
        }

        context = cyclePersistenceService.persistSnapshot(context);

        // T4-DQ: take the checkpoint HERE, immediately after the tree snapshot the checkpoint
        // references — a checkpoint whose snapshot does not yet exist is a point that cannot be
        // returned to. Every cycle, matching the snapshot cadence, and bounded by retention.
        if (checkpointService != null) {
            checkpointService.write(context);
        }

        cycleLoggingService.logCycleSummary(context);

        smsCycleIngestor.ingestCycle(context);

        log.info("Cycle {} complete. Result: {}, Merged: {}", context.cycleName(), context.cycleResultState(), context.merged());

        // T3-BY: preserve DURING the run, not only at an in-process terminal.
        //
        // T4-CA's preserve fires in the systemPaused branch, and its own comment says it runs
        // there because "an external watcher may kill it". But the watcher does not wait for a
        // pause: measured over 64 recorded runs, 4 ended AFTER their best cycle and every one of
        // them scored 0 — tails of 1, 3, 12 and 64 cycles, terminals deadline x3 and jvm-died.
        // One held a 23/23 artifact at cycle 71 of 74 and shipped a tree that will not compile.
        // A SIGTERM/SIGKILL five seconds apart is not a window a tree copy plus a verification
        // build can be trusted to finish in, so this preserves as it goes instead of trying to
        // react at the end.
        //
        // Interval-gated because preserve() runs a real build probe per candidate: firing every
        // cycle would add a build to every cycle. Gated on merged() too — an unmerged cycle
        // produced no new state worth the probe.
        //
        // T6-T: and at once when a merge leaves fewer of the operator's suite failing than the copy
        // already preserved -- the run's best tree must not wait for the interval it may not live to see.
        if (preservedArtifactService != null && (dueForMidRunPreserve(context.merged())
                || (context.merged() && suiteMeasure != null
                        && preservedArtifactService.improvesOnPreserved(suiteMeasure.ofTree())))) {
            preservedArtifactService.preserve(context);
        }

        // T5-BF follow-up: any pause reason raised INSIDE this tick (planner empty-backlog
        // injection limit, convergence brake, runaway guards, circuit breaker…) becomes a
        // behaviour event now — not silently a tick later, and never never.
        if (DerivedFacts.systemPaused(context)) {
            emitSystemPausedOnce(context.cycleName(), context.pausedReason(), 0);
        }
    }

    /**
     * T4-DQ slice 3, MID-RUN: the run is grinding — a full window with nothing landing — so return
     * to a point where work was still landing rather than carrying on down a path that has stopped
     * producing. Returns {@code true} when the loop went back, in which case the caller must END
     * THE CYCLE: the rest of the post-cycle tail describes the path just abandoned.
     *
     * <p>This entry point exists for the runs that never reach any terminal code at all. 55 of the
     * 115 recorded runs die on the harness deadline, which is a SIGTERM — no halt, no end report,
     * no chance to reconsider. For those, mid-run is the only moment there is.
     */
    boolean rewindIfGrinding(CycleContextData context) {
        if (context == null || !rootConvergenceTracker.grinding()) return false;
        return attemptRewind(context, "a full window of cycles landed nothing");
    }

    /**
     * T4-DQ slice 3, AT THE HALT: the run has decided to stop, for whatever reason. Before it
     * does, is there a point that landed work and has not been explored?
     *
     * <p><b>Ungated on the reason, and the field is why.</b> The first cut consulted the rewind
     * only when the convergence brake was halting, which reaches 14 of 115 recorded runs. Widening
     * it to the grind caught more, and then a forced run died at cycle 4 on
     * {@code exhaustion-runaway} — a THIRD path to the same place, with the same question worth
     * asking and nobody asking it. Every honest halt funnels through this one branch, so the
     * question belongs here rather than at each reason in turn
     * ([[feedback-one-invariant-one-home]]).
     *
     * <p>Only the halts that judge the PATH ({@link #REWINDABLE_HALTS}, T1-GP). A pause a person asked for, a
     * question the loop put to a person, and a suspension waiting on the endpoint (T1-FL) say nothing about this
     * path being bad; backing up to keep working would override the person or discard good work over a blip.
     */
    boolean rewindBeforeHalting(CycleContextData context) {
        if (context == null) return false;
        String reason = context.pausedReason();
        if (reason == null || !REWINDABLE_HALTS.contains(reason)) return false;
        return attemptRewind(context, "the run was about to halt (" + reason + ")");
    }

    /**
     * Ask the policy, and if it went back, clear the halt this cycle raised so the run continues.
     * The policy owns the bounds — how many rewinds a run gets, and which fork points remain
     * unexplored — so neither caller needs to know them.
     */
    private boolean attemptRewind(CycleContextData context, String why) {
        if (rewindPolicy == null) return false;
        var rewound = rewindPolicy.considerRewindInsteadOfHalting(
                context.cycleName(), rootConvergenceTracker.cyclesSinceProgress());
        if (rewound.isEmpty()) return false;

        settleAfterRewind(context, rewound.get().carriedContext(), false);
        log.warn("T4-DQ: cycle {} ends at the rewind ({}) — the remainder of its post-cycle work "
                + "describes the path that was just backed out of.", context.cycleName(), why);
        return true;
    }

    /**
     * T4-DQ: an operator asked the loop to return to {@code toCycleId}. Runs under the control
     * loop's own lock (empty when a cycle holds it), performs the restore, and then settles the
     * carried cycle context the same way the in-loop rewind does — which is the part the first
     * field rewinds lacked. Four operator rewinds in a row each restored cleanly and were each
     * undone within ten milliseconds: the checkpoint's holders put {@code systemPaused} back to
     * false, the untouched context still said {@code GOAL_FULFILLED}, and the next tick re-ran the
     * fulfilled terminal — re-pausing, re-preserving, and writing a goal-fulfilled end report over
     * the rewound tree. No cycle ever ran from the restored state.
     *
     * <p>A pause the person asked for is kept: rewinding is not the same as resuming, and the
     * response says which state the loop is left in.
     */
    public Optional<com.walpro.autobuilder.core.checkpoint.RewindService.Result> rewindAsOperator(
            String toCycleId, com.walpro.autobuilder.core.checkpoint.CacheMode mode) {
        if (rewindService == null) return Optional.empty();
        return runExclusively(() -> {
            String at = context != null && context.cycleName() != null ? context.cycleName() : toCycleId;
            var result = rewindService.rewindTo(toCycleId, mode, "operator", at);
            if (result.performed()) {
                settleAfterRewind(context, result.carriedContext(), true);
            }
            return result;
        });
    }

    /**
     * T4-EL: the operator's rewind as the endpoint asks for it. Performed at once when the loop is
     * between cycles (idle, paused, or the brief gap between ticks); otherwise QUEUED and performed
     * at the start of the next tick. Before this, a request made while a cycle ran was refused, and
     * in a run whose ticks follow each other within a millisecond (the {@code fast} profile every
     * preflight run uses) that was every request: a 3-second retry loop failed for four minutes, and
     * the refusal's advice -- pause first -- ends a preflight run as an operator stop (2026-11-08).
     */
    public OperatorRewindRequest requestOperatorRewind(String toCycleId,
                                                       com.walpro.autobuilder.core.checkpoint.CacheMode mode) {
        if (rewindService == null) return new OperatorRewindRequest(null, false);
        var now = rewindAsOperator(toCycleId, mode);
        if (now.isPresent()) return new OperatorRewindRequest(now.get(), false);
        QueuedRewind previous = queuedOperatorRewind.getAndSet(new QueuedRewind(toCycleId, mode));
        log.info("T4-EL: operator rewind to {} queued for the next cycle boundary{}", toCycleId,
                previous == null ? "" : " (replaces the queued rewind to " + previous.toCycleId() + ")");
        return new OperatorRewindRequest(null, true);
    }

    /** T4-EL: performs a queued operator rewind, if any; true when the loop was moved back. Caller holds the lock. */
    private boolean performQueuedOperatorRewind() {
        QueuedRewind queued = queuedOperatorRewind.getAndSet(null);
        if (queued == null || rewindService == null) return false;
        String at = context != null && context.cycleName() != null ? context.cycleName() : queued.toCycleId();
        var result = rewindService.rewindTo(queued.toCycleId(), queued.mode(), "operator", at);
        if (!result.performed()) {
            log.warn("T4-EL: the queued operator rewind to {} was refused at the boundary: {}",
                    queued.toCycleId(), result.refusedBecause());
            return false;
        }
        settleAfterRewind(context, result.carriedContext(), true);
        log.warn("T4-EL: queued operator rewind performed at the cycle boundary -- back to {} from {}",
                queued.toCycleId(), at);
        return true;
    }

    /**
     * The half of a rewind that the checkpoint cannot carry. The restore puts every holder back,
     * but the cycle context the scheduler reads on its next tick is not a holder: it is the record
     * of the cycle that just RAN, on the path that was just backed out of. Left alone, its result
     * state is re-processed as though it had just happened — a {@code GOAL_FULFILLED} pauses the
     * loop again, a {@code GOAL_EXHAUSTED} raises the exhaustion halt again — and the restored
     * state never gets a cycle. So the context is settled to "continue from here": no halt reason,
     * no exhaustion reason, result {@code CONTINUE}, the same reading the run had when it finished
     * the cycle the checkpoint was taken at. One home for both the policy's rewind and the operator's.
     *
     * <p>Which context gets settled matters as much as the settling. The checkpoint captures the
     * carried context as it stood when the point was taken (T4-DQ, 2026-09-14), and that is what
     * the next tick should read: its consecutive-cycle streaks, relayed rejection reasons and
     * build observations describe the restored tree. Settling the CURRENT context instead — the
     * only option before contexts were captured — hands the restored tree a description of the
     * path just backed out of, and restarts every streak from zero, which is how a rewind staged
     * to sit one cycle short of an escalation threshold could never reach it. The current context
     * remains the fallback for a point that carries none, and the rewind's result says which.
     *
     * @param current       the context of the cycle being backed out of — judged for a user pause,
     *                      and settled from only when {@code restored} is null
     * @param restored      the checkpoint's carried context, or null when the point carries none
     * @param keepUserPause whether a pause a person asked for survives (the operator's rewind keeps
     *                      it; the policy's never fires under one — see {@code REWINDABLE_HALTS})
     */
    private void settleAfterRewind(CycleContextData current, CycleContextData restored, boolean keepUserPause) {
        if (rootConvergenceTracker != null) {
            rootConvergenceTracker.resyncAfterRewind();
        }
        // A user pause is a fact about NOW, so it is read from the current context whatever the
        // restored one happened to record at the time it was taken.
        boolean userPaused = keepUserPause && current != null && "user-pause".equals(current.pausedReason());
        CycleContextData base = restored != null ? restored : current;
        if (base == null) return;
        // `context` is the service's own field, which the next tick reads.
        this.context = base
                .withPausedReason(userPaused ? "user-pause" : null)
                .withGoalExhaustedReason(null)
                .withCycleResultState(CycleResultState.CONTINUE);
        // The holder restore set these from the checkpoint; this makes the outcome not depend on
        // which tick the checkpoint happened to be written on. A kept user pause keeps its episode
        // flags too, so the next tick does not re-announce, re-preserve and re-report a pause the
        // person already has.
        systemPaused = userPaused;
        pauseEventEmitted = userPaused;
        endReportWrittenThisEpisode = userPaused;
    }

    /** T4-DQ: whether the loop stands paused by a person right now (survives an operator rewind). */
    public boolean userPaused() {
        return context != null && "user-pause".equals(context.pausedReason());
    }

    /**
     * T1-GP: the halts a rewind may answer -- the loop's own judgement that the path it is on is bad. Every other
     * pause is left alone: a person asked the loop to stop ({@code user-pause}, {@code user-edit}), the loop asked a
     * person ({@code diagnosis-request-unresolved}, T4-EU; {@code requirement-no-test-answers}, T6-U, where a different
     * path meets the same frozen tests), or it waits for the model endpoint ({@code llm-circuit-breaker}).
     *
     * <p>An allow-list, not a deny-list, because the deny-list failed the dangerous way: T4-EU's reason was minted in
     * another class and never added, so its escalations were rewound three times of four ({@code data/gradient},
     * 2026-11-13), and {@code user-edit} was never on it either. A reason missing from this list costs a rewind
     * the operator can still ask for; a reason missing from the old one overrode the operator.
     */
    private static final java.util.Set<String> REWINDABLE_HALTS = java.util.Set.of(
            com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker.HALT_SOURCE, "exhaustion-runaway", "stagnation-runaway", "root-exhaustion",
            "build-blocked-deadlock", "empty-backlog-injection-limit", "null-subgoal-halt", "planner-output-truncated");

    /**
     * T3-BY: is this cycle the one that should re-preserve? Counts MERGED cycles only — an
     * unmerged cycle produced no new state, so probing for it would spend a build on nothing —
     * and resets on firing so the interval is between preserves rather than since the run start.
     * Extracted from the cycle tail so the interval arithmetic is testable without a full tick.
     *
     * @param merged whether the just-finished cycle merged a mutation
     * @return true when the caller should preserve now
     */
    boolean dueForMidRunPreserve(boolean merged) {
        if (preserveIntervalCycles <= 0 || !merged) return false;
        if (++cyclesSincePreserve < preserveIntervalCycles) return false;
        cyclesSincePreserve = 0;
        return true;
    }

    /**
     * T2-CC/T1-DN/T2-ES: the promotion decision for an evolution {@code #NoDiff}, and the one
     * place the disagreement between "already implemented" and "criterion unmet" is judged.
     *
     * <p>Extracted from the tick so the REFUSAL BRANCH can be driven by a test. It sits four
     * hundred lines into a scheduled method with sixteen collaborators, so the escalation call
     * inside it was otherwise reachable only in the field — against a condition measured at zero
     * occurrences in 967 recorded cycles. An untestable branch guarding an unobservable condition
     * is not a guard at all.
     *
     * @return the context after promoting, or after refusing and counting the disagreement
     */
    CycleContextData promoteOnNoDiffOrRefuse(CycleContextData context) {
    if (context.hasStrongRequest(BasicSignals.EVOLUTION_NOOP, 0.5)) {
        com.walpro.autobuilder.core.lifecycle.ChannelRequest noOpSignal =
                context.peekRequest(BasicSignals.EVOLUTION_NOOP);
        context = context.consumeRequest(BasicSignals.EVOLUTION_NOOP);
        String noOpSubGoalId = context.currentSubGoalId();
        // T1-EE: evaluation may have fulfilled the signal's originating subgoal mid-cycle and
        // advanced the pointer. Reject the signal if it names a different subgoal than the
        // current one — promoting the wrong subgoal would leave it FULFILLED with zero observation.
        if (noOpSignal != null && noOpSignal.meta() != null) {
            Object signalSubGoalId = noOpSignal.meta().get("subGoalId");
            if (signalSubGoalId != null && !signalSubGoalId.toString().equals(noOpSubGoalId)) {
                log.debug("T1-EE: EVOLUTION_NOOP was for subGoalId={} but current is {} — discarding stale signal",
                        signalSubGoalId, noOpSubGoalId);
                noOpSubGoalId = null;
            }
        }
        if (noOpSubGoalId != null) {
            // T1-DN: outer gate — refuse promotion when concrete state contradicts the LLM.
            String refusalReason = whyRefuseNoDiffPromotion(context);
            // T4-BP step 3 on the #NoDiff route (run 18, 2026-07-06): the step-1 pass used to
            // run AFTER the promotion decision — recording only — so its ✗ landed on an
            // already-COMPLETED goal. That closed-but-unmet contradiction had no owner: T2-DR
            // treated it as a root-closure blocker and gave up the root on work nothing ever
            // retried (false give-up #4). Verify BEFORE deciding and let an unmet criterion
            // refuse the promotion; the pass map is banked either way so the retry ladder and
            // the evolution prompt see exactly the unmet work. Abstain (empty map / failure)
            // keeps the promotion — the closure edge re-verifies with its own gates.
            if (refusalReason == null && criteriaVerificationService != null) {
                Map<Integer, Boolean> verifiedNow = Map.of();
                try {
                    verifiedNow = criteriaVerificationService.verifyAndRecord(context, noOpSubGoalId);
                    if (!verifiedNow.isEmpty()) {
                        goalPlannerService.saveCriteriaPassStatus(noOpSubGoalId, verifiedNow);
                    }
                } catch (Exception e) {
                    log.warn("T4-BP-1: #NoDiff criteria verification failed (no answer — promotion proceeds): {}", e.getMessage());
                }
                if (verifiedNow.containsValue(Boolean.FALSE)) {
                    refusalReason = "verified-criteria-unmet";
                } else if (verifiedNow.isEmpty() && adoptedAndUnchanged()) {
                    refusalReason = VERIFICATION_ABSTAINED;
                }
            }
            if (refusalReason != null) {
                log.warn("T1-DN: refusing #NoDiff promotion — {} (subGoalId={})", refusalReason, noOpSubGoalId);
                context = context.issueRequest(ChannelRequest.of(BasicSignals.DIVERGENCE_REQUEST, 1.0, "noDiff-trust-gate:" + refusalReason, ChannelRequest.horizonFromDecay(1.0, 0.1)));
                // T2-ES: count the disagreement. The DIVERGENCE_REQUEST above is the loop
                // asking the same question differently, which is what produced 27 identical
                // cycles in the run this ticket was filed from; nothing counted the repeat, so
                // nothing could ever decide that asking again had stopped working.
                context = escalateNoDiffDisagreement(context, noOpSubGoalId, refusalReason);
            } else {
                log.info("Evolution noOp — #NoDiff implies current output satisfies all criteria. Promoting to FULFILLED (subGoalId={}).", noOpSubGoalId);
                // The disagreement is over: this promotion was allowed to proceed.
                context = context.withNoDiffRefusalStreak(0);
                consecutiveStagnatingCyclesWithoutMerge = 0;
                consecutiveSameFingerprintCycles = 0;
                lastEvaluatedScore = Double.NaN;
                context = context.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
                // Route through transitionGoal so banking the acceptance criteria is
                // paired with the status flip; calling applyGoalProgress(FULFILLED)
                // directly skips the bank and leaves criteriaPassStatus empty.
                goalPlannerService.transitionGoal(noOpSubGoalId,
                        com.walpro.autobuilder.goal.GoalStatus.COMPLETED,
                        "evolution #NoDiff — output already satisfies all criteria (T2-CC)");
                context = context
                        .consumeRequest(BasicSignals.SUBGOAL_EXHAUSTED)
                        .consumeRequest(BasicSignals.STAGNATION)
                        .consumeRequest(BasicSignals.REPETITION_DETECTED)
                        .consumeRequest(BasicSignals.LOW_CONFIDENCE)
                        .withStagnationCircuitBreakerActive(false)
                        .withGoalProgress(GoalProgressState.NOT_EVALUATED);
            }
        }
    }
        return context;
    }

    /** T2-ES: how many identical disagreements before the loop changes the question. */
    static final String NODIFF_ESCALATION_PARAM = "escalation.nodiff-disagreement-cycles";
    static final int NODIFF_ESCALATION_DEFAULT = 3;

    /**
     * T2-ES: count one refused {@code #NoDiff} promotion, and when the same subgoal has produced
     * enough of them, escalate instead of asking again.
     *
     * <p>The ticket's measurement: 27 of 110 cycles on one subgoal, every one of them emitting the
     * identical pair of statements — evolution saying the implementation is already present, the
     * promotion gate saying the criterion is unmet. Both were right. What was missing was anything
     * that treated the DISAGREEMENT as information rather than as a reason to re-prompt, and the
     * only thing that eventually stopped it was a run-level emergency brake twenty cycles later.
     *
     * <p>Everything the injected item says is derived: the criterion is the planner's own text, the
     * count is observed, and the structural differences are computed against the project's own
     * peers by the analyzer that already owns that question. No framework or domain vocabulary
     * enters framework code.
     */
    // Package-private: the seam the wiring test drives, because reaching it through a full tick
    // needs every collaborator the service has and would test the scheduler, not this decision.
    CycleContextData escalateNoDiffDisagreement(CycleContextData context, String subGoalId,
                                               String refusalReason) {
        // Only the criteria disagreement counts. A refusal because the build is broken is a
        // different problem with its own actuator, and letting it share this counter would both
        // raise an item with no criterion to name and RESET the streak, masking a real
        // disagreement underneath a passing build.
        if (!isCriteriaDisagreement(refusalReason)) {
            return context;
        }
        int streak = context.noDiffRefusalStreak() + 1;
        context = context.withNoDiffRefusalStreak(streak);
        int threshold = tuningParameterStore != null
                ? (int) Math.round(tuningParameterStore.get(NODIFF_ESCALATION_PARAM, NODIFF_ESCALATION_DEFAULT))
                : NODIFF_ESCALATION_DEFAULT;
        log.info("T2-ES: #NoDiff disagreement {} of {} for subGoalId={}", streak, threshold, subGoalId);
        if (streak < threshold || blockerSubgoalInjector == null) {
            return context;
        }

        List<String> unmet = unmetCriteriaOf(context);
        if (unmet.isEmpty() && VERIFICATION_ABSTAINED.equals(refusalReason) && context.currentSubGoalCriteria() != null) {
            // T4-FL: nothing was shown unmet because nothing could be checked; every criterion is still unshown.
            unmet = List.copyOf(context.currentSubGoalCriteria());
        }
        List<String> differences = List.of();
        if (wiringFactsAnalyzer != null && context.previousOutput() != null) {
            try {
                differences = wiringFactsAnalyzer.peerAnnotationAnomalies(context.previousOutput());
            } catch (RuntimeException e) {
                log.debug("T2-ES: peer anomaly scan failed, escalating without it: {}", e.getMessage());
            }
        }

        var escalation = blockerSubgoalInjector.injectNoDiffDisagreementRedirection(unmet, streak, differences);
        if (behaviourLogger != null) {
            behaviourLogger.noDiffDisagreementEscalated(context.cycleName(), subGoalId, streak,
                    unmet, differences, escalation.injectedGoalId(), escalation.outcome());
        }
        // Whether it injected or was refused, the streak restarts: the next repeat is a new run at
        // the threshold rather than an escalation on every cycle from here on.
        return context.withNoDiffRefusalStreak(0);
    }

    /**
     * Both {@code criteria-unmet} and {@code verified-criteria-unmet} are this disagreement, and so is
     * {@value #VERIFICATION_ABSTAINED}: "already implemented" against criteria nothing could show met.
     */
    private static boolean isCriteriaDisagreement(String refusalReason) {
        return refusalReason != null
                && (refusalReason.endsWith("criteria-unmet") || refusalReason.equals(VERIFICATION_ABSTAINED));
    }

    /**
     * T4-FL: the refusal of an 'already implemented' answer that criteria verification could not check, on an adopted
     * tree nothing has changed since adoption.
     *
     * <p>T4-BP let an abstaining verification keep the promotion -- the closure edge re-verifies with its own gates. On
     * a tree the loop wrote, every line of it was written for this goal, so "the code is there" is a fair reading. On an
     * adopted tree that is untouched, the code was there before the work was asked for: T4-FG attempt
     * 2026-11-23_20-21-54 on a copy of Autobuilder's own code promoted three work items this way with nothing changed,
     * verification abstaining every time (the files were too large to show whole), and the planner then refused to
     * plan the same work again as a duplicate of a completed item.
     */
    static final String VERIFICATION_ABSTAINED = "verification-abstained";

    /** T4-FL: an adopted tree with no file changed or added since adoption; false for a tree the loop writes itself. */
    boolean adoptedAndUnchanged() {
        if (adoptionManifest == null) return false;
        return adoptionManifest.changes().map(c -> c.changedOrAdded().isEmpty() && c.removed().isEmpty()).orElse(false);
    }

    /**
     * The acceptance criteria currently recorded as failing, in the planner's words.
     *
     * <p><b>The banked map is keyed from ONE.</b> Both writers agree on that: the criteria
     * verification service builds its pass map as {@code passMap.get(i + 1)}, and the operator
     * endpoint writes {@code status.put(criterionIndex, true)} after range-checking from 1. Read
     * from zero and the first failing criterion is invisible while every other one names the text
     * above it — an escalation that quotes the wrong requirement back at the model.
     *
     * <p>Noted rather than fixed here: {@code EvolutionProtocolContract.criteriaProgressBlock}
     * reads the same map from zero. It renders an absent key the same as a false one, so the block
     * reads as pessimistic rather than wrong, but the two conventions should not both exist.
     */
    private static List<String> unmetCriteriaOf(CycleContextData context) {
        Map<Integer, Boolean> status = context.cumulativeCriteriaStatus();
        List<String> criteria = context.currentSubGoalCriteria();
        if (status == null || status.isEmpty() || criteria == null) return List.of();
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < criteria.size(); i++) {
            if (Boolean.FALSE.equals(status.get(i + 1))) out.add(criteria.get(i));
        }
        return List.copyOf(out);
    }

    /**
     * T1-DN: returns null when #NoDiff promotion is safe, or a short reason string when it
     * should be refused. Refuses if the build is known-broken or any criterion is unmet.
     */
    private String whyRefuseNoDiffPromotion(CycleContextData context) {
        BuildOutcome buildOutcome = context.buildOutcome();
        if (buildOutcome != null && buildOutcome.failed()) {
            return "build-failed";
        }
        Map<Integer, Boolean> criteriaStatus = context.cumulativeCriteriaStatus();
        if (criteriaStatus != null && criteriaStatus.containsValue(Boolean.FALSE)) {
            return "criteria-unmet";
        }
        return null;
    }

    // T2-AP: update plateauCycles based on this cycle's evaluation outcome.
    private CycleContextData trackScorePlateau(CycleContextData ctx) {
        if (ctx.evaluationOutcome() == null) {
            return ctx; // no evaluation this cycle — plateau unchanged
        }
        double currentScore = ctx.score();
        MutationAcceptanceState state = ctx.mutationState();

        if (state == MutationAcceptanceState.ACCEPTED) {
            int plateau;
            if (!Double.isNaN(lastEvaluatedScore) && Math.abs(currentScore - lastEvaluatedScore) < PLATEAU_BAND) {
                plateau = ctx.plateauCycles() + 1;
            } else {
                plateau = 0; // genuine improvement or first evaluation
            }
            lastEvaluatedScore = currentScore;
            ctx = ctx.withPlateauCycles(plateau);
            if (plateau >= PLATEAU_THRESHOLD) {
                log.warn("Score plateau: {} consecutive flat accepted cycles (score={}). Emitting SCORE_PLATEAU.", plateau, currentScore);
                ctx = ctx.issueRequest(ChannelRequest.of(BasicSignals.SCORE_PLATEAU, 1.0, "score-plateau", ChannelRequest.horizonFromDecay(1.0, 0.05)));
            }
        } else {
            // Mutation rejected — system already reacting, reset plateau
            lastEvaluatedScore = currentScore;
            ctx = ctx.withPlateauCycles(0).consumeRequest(BasicSignals.SCORE_PLATEAU);
        }
        return ctx;
    }

    public void bootstrapOnce() {
        // T1-FD: bootstrap resets/seeds filesystem + goal state — serialize behind any running
        // cycle (same blocking semantics as forceReset; a deliberate heavyweight user action).
        lock.lock();
        try {
            init(); // respects reset-on-start flag and existing bootstrap logic
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Force a full system reset: purges the goal graph, wipes mutation/output/snapshot folders,
     * re-reads {@code bootstrap/seed.txt} as the new root goal, then runs a fresh cycle. Used by
     * the graph browser's "Reset" button so the loop can be restarted without restarting the JVM.
     */
    public void forceReset() {
        lock.lock();
        try {
            log.warn("Manual reset requested via API — clearing graph, filesystem, and goal stack");
            systemResetConfig.resetSystemForce();

            fileService.ensureFolderExists("output");

            consecutiveSubgoalExhaustionsWithoutMerge = 0;
            consecutiveStagnatingCyclesWithoutMerge = 0;
            consecutiveSameFingerprintCycles = 0;
            consecutiveZeroWorkCycles = 0;
            lastEvaluatedScore = Double.NaN;
            systemPaused = false;
            context = null;
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            lock.unlock();
        }
        runRequestedCycle();
    }

    /**
     * Runs a coverage retrospective against the root goal and injects any missing features
     * as new first-wave subgoals.  If gaps are found, clears SYSTEM_PAUSED and GOAL_EXHAUSTED
     * from the cycle context so the scheduler can resume.
     *
     * @return list of injected feature descriptions; empty if no gaps found
     */
    /**
     * T4-EC slice 4: a project brought in between cycles, under the lock a cycle holds. T4-EG: it lands pending, and the
     * loop holds until it is kept (then goes on from the new state) or cancelled.
     */
    public com.walpro.autobuilder.core.merge.ProjectInputService.Report bringInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs,
            com.walpro.autobuilder.core.merge.ProjectInputService.Request request) throws IOException {
        lock.lock();
        try {
            var report = inputs.bring(request);
            pointOutsideACycle("an input was brought in");
            return report;
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-ES: the project's next input, stated in words, taken between cycles under the lock a cycle holds. It lands at
     * once (it moves no file): the loop goes on from the goal tree as it then stands.
     */
    public com.walpro.autobuilder.core.coldread.StatedInputService.Report takeStatedInput(
            com.walpro.autobuilder.core.coldread.StatedInputService inputs, String text, String by) throws IOException {
        lock.lock();
        try {
            var report = inputs.take(text, by);
            if (rootConvergenceTracker != null) rootConvergenceTracker.inputArrived();
            pointOutsideACycle("an input was stated");
            return report;
        } finally {
            lock.unlock();
        }
    }

    /** T4-EG: a pending import cancelled between cycles, under the lock a cycle holds. */
    public com.walpro.autobuilder.goal.purpose.InputEvent cancelInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String by) throws IOException {
        lock.lock();
        try {
            var event = inputs.cancel(id, by);
            if (rootConvergenceTracker != null) rootConvergenceTracker.inputArrived();
            if (context != null) {
                context = context.withPausedReason(null).withGoalExhaustedReason(null)
                        .withCycleResultState(CycleResultState.CONTINUE);
            }
            systemPaused = false;
            pointOutsideACycle("an import was cancelled");
            return event;
        } finally {
            lock.unlock();
        }
    }

    /** T4-EC slice 5: a conflict decided between cycles, under the lock a cycle holds. */
    public com.walpro.autobuilder.goal.purpose.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by) throws IOException {
        return decideConflict(inputs, id, decision, by, null);
    }

    /**
     * T4-EG: an import waits to be kept or cancelled, so the loop holds: it does not work on a project that may not stay
     * as it is (user, 2026-11-04). Read from the ledger each tick, so a hold cannot outlive its import. Not a halt -- a
     * halt settles on the furthest branch, and that rewind would take the pending import away with it.
     */
    private boolean importPending() {
        var purpose = goalPlannerService != null ? goalPlannerService.purpose() : null;
        return purpose != null && !purpose.pendingImports().isEmpty();
    }

    /** T4-ED: as above, with the operator's own resolution for an {@code own} decision. */
    public com.walpro.autobuilder.goal.purpose.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution) throws IOException {
        return decideConflict(inputs, id, decision, by, resolution, null);
    }

    /** T4-EY: as above, with whose words the decision is (the model's suggestion taken unedited, or the operator's). */
    public com.walpro.autobuilder.goal.purpose.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution, Boolean suggested) throws IOException {
        return decideConflict(inputs, id, decision, by, resolution, suggested, null);
    }

    /** T1-GX: as above, with the side an own merge of a file both projects have starts from (null: a combination). */
    public com.walpro.autobuilder.goal.purpose.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution, Boolean suggested, String base) throws IOException {
        lock.lock();
        try {
            var event = inputs.decide(id, decision, by, resolution, suggested, base);
            if (context != null) {
                context = context.withPausedReason(null).withGoalExhaustedReason(null)
                        .withCycleResultState(CycleResultState.CONTINUE);
            }
            systemPaused = false;
            pointOutsideACycle("a conflict was decided");
            return event;
        } finally {
            lock.unlock();
        }
    }

    /** T4-EG: a pending import kept, between cycles, under the lock a cycle holds; the project is continued from here. */
    public com.walpro.autobuilder.goal.purpose.InputEvent keepInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String by) {
        lock.lock();
        try {
            var event = inputs.keep(id, by);
            // Kept, it is the project: the loop goes on from the new state, a finished project included.
            if (rootConvergenceTracker != null) rootConvergenceTracker.inputArrived();
            if (context != null) {
                context = context.withPausedReason(null).withGoalExhaustedReason(null)
                        .withCycleResultState(CycleResultState.CONTINUE);
            }
            systemPaused = false;
            pointOutsideACycle("an import was kept");
            return event;
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-EG: the state changed outside a cycle, so a Continue must find it as it is now: a point, with the carried
     * context the next tick reads. Without one the newest point is the end of the last cycle, from before the change.
     */
    private void pointOutsideACycle(String why) {
        if (checkpointService != null) checkpointService.writePoint(context, why);
    }

    public CoverageReviewResult triggerCoverageReview() {
        lock.lock();
        try {
            CoverageReviewResult result = goalPlannerService.triggerManualCoverageReview();
            if (!result.injected().isEmpty() && context != null) {
                context = context
                        .withPausedReason(null)
                        .withGoalExhaustedReason(null)
                        .withCycleResultState(CycleResultState.CONTINUE);
                log.info("coverage-review: cleared SYSTEM_PAUSED + goal-exhausted reason — loop will resume on next cycle");
            }
            return result;
        } finally {
            lock.unlock();
        }
    }
}
