package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.adapter.KernelArtifactPublisher;
import com.walpro.autobuilder.adapter.ProjectKernel;
import com.walpro.autobuilder.build.ProtectedPaths;
import com.walpro.autobuilder.core.bootstrap.BuildSystemBootstrap;
import com.walpro.autobuilder.core.build.StagedLineageRepair;
import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.CheckpointService;
import com.walpro.autobuilder.core.checkpoint.RewindService;
import com.walpro.autobuilder.core.init.StartMode;
import com.walpro.autobuilder.core.init.StartModeService;
import com.walpro.autobuilder.core.init.SystemResetConfig;
import com.walpro.autobuilder.core.lifecycle.SeedCoordinator;
import com.walpro.autobuilder.goal.GoalCommands;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.goal.GoalTreeSync;
import com.walpro.autobuilder.goal.ResumeRegrounding;
import com.walpro.autobuilder.goal.purpose.PurposeService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.checkpoint.CheckpointRecord;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.settings.AutobuilderConfigProperties;
import com.walpro.autobuilder.structure.AdoptionManifest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * T4-MC step 3: the project's life outside its cycles -- how a run begins (a new project, an adopted one, a continued
 * lineage, or held until told), Continue's return to the point the project stands at, the root goal an adopted project
 * is given, the reset on disk, and opening and recovering the project journal. It holds the start's own state: whether
 * the start was refused and the run holds, whether an adopted project still waits for a goal, whether the first cycle
 * is owed.
 *
 * <p>What a start or a Continue restores into the run's state between cycles (the carried cycle context, the halt flags,
 * the service's own recorded decisions) is returned as a {@link Continued} for {@link AutobuilderService} to take over,
 * which holds that state until T4-MC step 5 gives it to {@link RunCoordinator}. Commands that need the run lock and a
 * point written afterwards ({@code startNow}, {@code setRootGoal}, the reset) are entered through the service, which
 * holds the lock and writes the point, for the same reason (see {@code docs/architecture/T4-MC.md}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "how this run began -- refused and holding, waiting for a goal, the first cycle owed: facts about this "
                + "JVM's start, never part of a point a run goes back to")
public class ProjectLifecycle {

    private final RunSettings settings;
    private final RunCoordinator run;
    private final StartModeService startModeService;
    private final SeedCoordinator seedCoordinator;
    private final BuildSystemBootstrap buildSystemBootstrap;
    private final FileService fileService;
    private final AutobuilderConfigProperties autobuilderConfig;
    private final SystemResetConfig systemResetConfig;
    /** T4-CQ: records an adopted tree's member-protected text. */
    private final ProtectedPaths protectedPaths;
    /** T4-DK: the digest of the adopted tree, recorded at adoption. */
    private final AdoptionManifest adoptionManifest;
    /**
     * T4-DR: the tree-property repairs, shared with the merge path, applied once -- staged -- to the tree a
     * CONTINUE_LINEAGE run is handed, because a merge is an event that run may never have.
     */
    private final StagedLineageRepair stagedLineageRepair;
    private final KernelArtifactPublisher kernelPublisher;
    private final ProjectKernel projectKernel;
    private final GoalTree goalTree;
    private final GoalCommands goalCommands;
    private final GoalTreeSync goalTreeSync;
    private final PurposeService purposeService;
    private final CheckpointService checkpointService;
    private final RewindService rewindService;

    /**
     * What a Continue restored, for the holder of the run's state between cycles to take over: the point it stands
     * at, the cycle context that point carried (null when it carries none) and what the restore reported.
     */
    public record Continued(String at, CheckpointRecord point,
                            CycleContextData restored, List<String> failures) {
    }

    /** A release of a held run: the decision acted on (or the refusal), and what a Continue restored, or null. */
    public record Started(StartModeService.Decision decision, Continued continued) {
    }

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

    /**
     * The start at boot (and again for {@code /bootstrap}): decides how this run begins and does it -- or holds, when the
     * mode does not fit the tree (T4-DP), or waits for a goal, when an adopted project has none (T4-CQ).
     *
     * @return what a Continue restored, for the run state's holder to take over (see {@link Continued}); empty when
     *         nothing was continued from a point
     */
    Optional<Continued> start() throws IOException {
        if (!settings.bootstrapEnabled()) {
            log.warn("Autobuilder bootstrap disabled via configuration (autobuilder.bootstrap.enabled=false)");
            return Optional.empty();
        }

        // T4-DP: how this run begins, said once and checked against what is actually in the tree.
        // The check is not ceremony: NEW_PROJECT clears output/, the standard entry point defaulted
        // to it, and on 2026-09-03 the target was a codebase the loop had not written.
        StartModeService.Decision start = startModeService.decide();
        if (!start.allowed()) {
            log.warn("T4-DP: refusing to start in {} — {}", start.mode(), start.explanation());
            log.warn("T4-DP: nothing on disk has been touched. Set autobuilder.start.mode to a mode "
                    + "this tree supports, then restart.");
            startRefused = true;
            return Optional.empty();
        }
        Continued continued = performStart(start);
        StartMode startedAs = start.mode();
        // T4-CQ: the adopted text is the authority for "keep what exists"; it is recorded before any
        // cycle can write, and a baseline already there (a restart of the same adoption) is kept.
        if (startedAs == StartMode.ADOPT_PROJECT) protectedPaths.recordAdoptionBaseline();
        // T4-DK: and the digest of every adopted file, so "was anything changed?" is a fact, not a reading.
        if (startedAs == StartMode.ADOPT_PROJECT) adoptionManifest.recordIfAbsent();
        if (startedAs == StartMode.ADOPT_PROJECT && goalTree.getRootGoal() == null) {
            awaitingGoal = true;
            log.warn("T4-CQ: adopted {} and it has no goal yet, so the loop is waiting rather than "
                    + "cycling. Read it with GET /autobuilder/cold-read and set one with "
                    + "POST /autobuilder/goal.", startModeService.situation());
            return Optional.ofNullable(continued);
        }
        repairInheritedTree(startedAs);
        firstCycleWhenReady = true;
        return Optional.ofNullable(continued);
    }

    /** T4-EG: the first cycle is owed once the application is up (see {@link #runFirstCycle}). */
    private volatile boolean firstCycleWhenReady = false;

    /**
     * The first cycle, once every bean exists. It used to run at the end of {@code init}, inside this bean's own
     * creation, so the state manifest could not hand the service over: the first cycle's checkpoint was written
     * without its decisions (field, 2026-11-04: "checkpoint was incomplete when taken: autobuilderService:
     * unresolvable -- currently in creation"), and a Continue from that point re-ran a fulfilled terminal.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void runFirstCycle() {
        if (!firstCycleWhenReady) return;
        firstCycleWhenReady = false;
        run.tick();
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
        if (startedAs != StartMode.CONTINUE_LINEAGE) return;
        try {
            log.info("T4-DR: continuing a lineage — checking the tree as found for structural "
                    + "findings the loop can already repair, before the first cycle.");
            // T4-MH: only staged -- repaired in a copy, built, then published; never written into output/ directly.
            stagedLineageRepair.repair();
        } catch (Exception e) {
            // Best-effort, exactly as on the merge path: a repair that cannot run must never stop
            // a run from starting.
            log.warn("T4-DR: start-of-run tree repair could not run — {}", e.toString());
        }
    }

    /**
     * T4-CQ: the root goal of an adopted project, set by the operator. T4-ML: a command like the others -- between
     * cycles, under the run lock, with a point written so a Continue finds the goal (it was the controller's own,
     * unlocked, so two requests could both find no root); the caller ({@code AutobuilderService.setRootGoal}) holds the
     * lock and writes the point, which carries the cycle context it holds until T4-MC step 5.
     *
     * @return the new root goal's id
     * @throws IllegalStateException when the run already has a root goal
     */
    String setRootGoal(String goalText) {
        var existing = goalTree.getRootGoal();
        if (existing != null) {
            throw new IllegalStateException("This run already has a root goal (" + existing.getId()
                    + "). Replacing what a run is pursuing is a different run, not an edit.");
        }
        String goalId = "goal-" + java.util.UUID.randomUUID();
        try {
            fileService.ensureFolderExists("bootstrap");
            // Written as given, not stripped: bootstrap/seed.obligations.txt is keyed to the seed's
            // hash, so re-posting a target's own seed with its indentation trimmed moved the seed
            // and silently dropped the operator's obligations (first adopted run, 2026-09-24).
            fileService.writeFile("bootstrap/seed.txt", goalText);
        } catch (IOException e) {
            // The live goal still gets set: losing the durable copy costs a restart, not the run.
            log.warn("T4-CQ: could not persist the goal to bootstrap/seed.txt: {}", e.getMessage());
        }
        // The same bytes as the seed file, for the same reason: obligations are keyed to the hash
        // of the root goal's text, and a stripped copy never matched (both adopted runs of
        // 2026-09-24 read SEED_MOVED). A seed-driven run keeps its text as written, so this does too.
        goalCommands.addInitialGoal(goalId, goalText, "operator");
        goalProvided();
        log.warn("T4-CQ: root goal set by request on an adopted project — {}", goalId);
        return goalId;
    }

    /**
     * T4-CQ: a goal arrived for an adopted project, so it may start working. Called by {@link #setRootGoal} and by the
     * reverse-engineering job once its goal tree exists -- the loop is held until then, so no cycle runs beside it.
     */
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
     * <p>T4-MC: under the run lock, like every other change to the run's state, so a release cannot interleave with a
     * pause, a rewind or an input that holds it; the caller ({@code AutobuilderService.startNow}) holds it.
     *
     * @return the decision that was acted on, or the refusal that stopped it, with what a Continue restored
     */
    Started startNow(StartMode requested) throws IOException {
        if (!startRefused) {
            return new Started(new StartModeService.Decision(false, startModeService.mode(),
                    startModeService.situation(),
                    "this run has already started; a start mode is chosen once, so restart to change it"), null);
        }
        startModeService.setMode(requested);
        StartModeService.Decision decision = startModeService.decide();
        if (!decision.allowed()) {
            log.warn("T4-DP: refusing to start in {} — {}", decision.mode(), decision.explanation());
            return new Started(decision, null);
        }
        Continued continued = performStart(decision);
        // Last, and only once the start actually succeeded: until this flips the scheduler stays
        // idle, which is what makes a refused or held run leave the disk alone.
        startRefused = false;
        log.warn("T4-DP: released by request — starting in {}", decision.mode());
        return new Started(decision, continued);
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
     *
     * <p>T4-MC step 3: the restore happens here; what it restored into the run's own state -- the carried cycle
     * context, the halt flags, the decisions the point recorded for the service -- is returned for the service to take
     * over ({@code AutobuilderService.continuedFrom}), until step 5 gives that state to {@code RunCoordinator}.
     *
     * @return what was restored, or null when the project goes on from the state on disk
     */
    private Continued continueProject() {
        var standing = checkpointService.standing();
        if (standing.isEmpty()) {
            log.info("T4-EG: continuing with no point to return to -- the tree and goals as they are on disk.");
            return null;
        }
        String at = standing.get().cycleId();
        var result = rewindService.rewindTo(at, CacheMode.FAITHFUL, "continue", at);
        if (!result.performed()) {
            log.warn("T4-EG: continuing from {} was refused ({}) -- the tree and goals as they are on disk.",
                    at, result.refusedBecause());
            return null;
        }
        return new Continued(at, standing.get(), result.carriedContext(), result.failures());
    }

    /** The start actions themselves, shared by the boot path and the release. */
    private Continued performStart(StartModeService.Decision start) throws IOException {
        StartMode mode = start.mode();
        log.info("T4-DP: starting in {} ({}) — {}", mode, start.situation(), start.explanation());

        // T4-DP: NEW_PROJECT is the only mode that may clear the tree, and ADOPT_PROJECT neither
        // clears it nor seeds over what someone else wrote. T4-EG: CONTINUE_LINEAGE is the project
        // exactly as it was left (continueProject).
        boolean treeCleared = false;
        Continued continued = null;
        if (mode == StartMode.CONTINUE_LINEAGE) {
            if (kernelPublisher.hasJournal()) {
                recoverJournal();
                new ResumeRegrounding(goalTree, goalCommands).reground("Resumed kernel lineage");
            } else {
                continued = continueProject();
            }
        } else if (mode.discardsTheTree() && autobuilderConfig.isResetOnStart()) {
            log.warn("Autobuilder system reset triggered via config (ProjectLifecycle)");
            systemResetConfig.resetSystem();
            treeCleared = true;
        }

        // T4-DP slice 3: after the start has actually happened, never before — NEW_PROJECT clears
        // meta/, so a record written first would be deleted by the step it describes.
        startModeService.recordStart(start, treeCleared);

        if (mode != StartMode.ADOPT_PROJECT) {
            seedCoordinator.seedFromFileIfNecessary();
        } else {
            log.info("T4-DP: ADOPT_PROJECT — not seeding a goal over a codebase the loop did not "
                    + "write. Read it with GET /autobuilder/cold-read and set one deliberately.");
        }

        fileService.ensureFolderExists("output");

        // T3-BT: seed build system skeleton into output/ before cycle 1 so that mvn compile
        // succeeds on the first invocation and BUILD_FIX is not injected at session start.
        if (!kernelPublisher.hasJournal()) {
            buildSystemBootstrap.seedBuildSystemIfNecessary();
        }
        kernelPublisher.initialize(goalTree.getRootGoal(), purposeService.specification(),
                goalTree.getAllGoals());
        return continued;
    }

    /**
     * The reset on disk the graph browser's "Reset" button asks for: the goal graph purged, the mutation, output and
     * snapshot folders wiped. The caller ({@code AutobuilderService.forceReset}) holds the run lock, clears the run's
     * state and runs a fresh cycle.
     */
    void resetOnDisk() throws IOException {
        log.warn("Manual reset requested via API — clearing graph, filesystem, and goal stack");
        systemResetConfig.resetSystemForce();
        fileService.ensureFolderExists("output");
    }

    /**
     * T4-KJ, T4-KK: finish or roll back an interrupted publication, import any goal the journal does not hold yet,
     * then restore the goal view from the journal (T4-MJ: the journal is the source of the goals it holds), which
     * also brings back any goal a changed definition reopened.
     */
    void recoverJournal() throws IOException {
        kernelPublisher.recover();
        goalTreeSync.importGoalsTheJournalLacks();
        goalTreeSync.recoverJournalGoals();
    }

    /**
     * Opens the project journal once the root goal has a specification. Startup opens it too; this covers a goal
     * set after the start.
     */
    void openProjectJournal() {
        GoalView root = goalTree.getRootGoal();
        String specification = purposeService.specification();
        if (root == null || specification == null || specification.isBlank()) return;
        try {
            projectKernel.open(root.getId(), specification, goalTree.getAllGoals());
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Cannot initialize the publication journal", e);
        }
    }
}
