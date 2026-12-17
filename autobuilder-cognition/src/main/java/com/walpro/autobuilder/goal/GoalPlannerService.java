package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;

import com.walpro.autobuilder.analysis.coverage.CoverageRetrospectiveService;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.SignalType;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphState;
import com.walpro.autobuilder.model.GoalProgressState;
import jakarta.annotation.PostConstruct;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.SubgoalOrigin;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalKind;
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.build.ClosureClaimVerifier;
import com.walpro.autobuilder.run.goal.GoalTransition;
import com.walpro.autobuilder.protocol.RequirementPhrasingNormalizer;
import com.walpro.autobuilder.run.goal.SeedRequirements;
@Slf4j
@Service
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the goal tree persists to meta/GoalStack.json and the graph, and its status history "
                + "to the T4-DQ transition log")
public class GoalPlannerService implements com.walpro.autobuilder.analysis.GoalReadings {

    /** The test gate's work item, followed by the gate's blocker as it was when the item was made. */
    public static final String TEST_SUITE_WORK_ITEM = "[BUILD_FIX] Make the project's own test suite pass — ";




    final FileService fileService;
    final GoalGraphService goalGraphService;
    private final GoalPlannerConfigProperties goalPlannerConfig;

    /** Coverage retrospective — optional, wired by Spring if present. Null in tests that don't need it. */
    @Setter
    @Autowired(required = false)
    CoverageRetrospectiveService coverageRetrospectiveService;


    /**
     * T4-DT: the same exercisability question the probe asks, used here only to give a refused
     * closure's work item a done-when the probe can re-check.
     */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.ExercisableCriterionQuery exercisableCriterionQuery;

    /** T1-DE: similarity dedup for coverage-review — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    GoalSimilarityService goalSimilarityService;

    /** T4-AJ: semantic equivalence reviewer for orphan adoption — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    GoalAdoptionService goalAdoptionService;

    /** T4-BP: code-aware feature verification for the T2-EA coverage gate — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService criteriaVerificationService;

    /** T4-MJ, T4-MN: the project journal, the source of every goal it holds; required. */
    private final GoalLifecycleCommands journalGoals;

    /** T4-MD steps 2 and 8: every goal creation, definition, status and working-state change, and saving the tree. */
    final GoalCommands commands;

    /** A planner over a tree of its own (tests, and every caller that does not share a tree). */
    public GoalPlannerService(FileService fileService, GoalGraphService goalGraphService,
                              GoalPlannerConfigProperties goalPlannerConfig, GoalLifecycleCommands journalGoals) {
        this(fileService, goalGraphService, goalPlannerConfig, journalGoals, new GoalTree(fileService, goalPlannerConfig));
    }

    /** A planner over the given tree, changing it through commands of its own (the inputs read from the files alone). */
    public GoalPlannerService(FileService fileService, GoalGraphService goalGraphService,
                              GoalPlannerConfigProperties goalPlannerConfig, GoalLifecycleCommands journalGoals,
                              GoalTree tree) {
        this(fileService, goalGraphService, goalPlannerConfig, journalGoals, tree,
                new GoalCommands(journalGoals, tree, goalGraphService,
                        com.walpro.autobuilder.goal.purpose.PurposeService.fileOnly(fileService), goalPlannerConfig));
    }

    /**
     * T4-MD step 6: the planner reads the goal tree readers read ({@link GoalTree}); step 8: it changes it through
     * {@link GoalCommands}, the one writer.
     */
    @Autowired
    public GoalPlannerService(FileService fileService, GoalGraphService goalGraphService,
                              GoalPlannerConfigProperties goalPlannerConfig, GoalLifecycleCommands journalGoals,
                              GoalTree tree, GoalCommands commands) {
        this.fileService = fileService;
        this.goalGraphService = goalGraphService;
        this.goalPlannerConfig = goalPlannerConfig;
        this.journalGoals = journalGoals;
        this.tree = tree;
        this.commands = commands;
        this.current = tree.current;
    }

    /** T4-MD step 6: the goals, the root, the planning wave and the pointer; read-only to everyone outside. */
    final GoalTree tree;

    /** T6-T: the objective met by the project's own tests, with the criteria still open no longer moving. */
    @Setter
    @Autowired(required = false)
    ObjectiveMetClosure objectiveMetClosure;


    /** Spec-grounding of authored criteria (run 19) — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.agent.evaluation.CriteriaGroundingService criteriaGroundingService;

    /** T4-AN-8: runnable-artifact gate at the completion edge — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.PackageGate packageGate;

    /** T4-AN-2: test-run gate at the completion edge — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.TestRunGate testRunGate;

    /** T6-T: the operator's suite on the merged tree, recorded at a give-up and read at the root give-up. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.OperatorSuiteMeasure suiteMeasure;

    /** Off: a given-up blocker is never reopened because the suite moved past it (as before option B'). */
    @org.springframework.beans.factory.annotation.Value("${autobuilder.goal.reopen-when-suite-moved:true}")
    boolean reopenWhenSuiteMoved = true;

    /** T4-CQ: observes what an unasserted entry point returns; optional in narrow tests. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.ValueObservationProbe valueObservationProbe;

    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.ProtectedPaths protectedPaths;

    /**
     * T4-CQ: writes the seed's obligations file, markers included, when a root goal is set and the
     * target has none -- optional, present only where {@code autobuilder.obligations.generate} is on.
     */
    @Setter
    @Autowired(required = false)
    private SeedObligationsGenerator seedObligationsGenerator;

    /** T4-BV: execution-observation boot gate at the completion edge — optional, wired by Spring if present. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.BootGate bootGate;

    /**
     * T4-BN-3 slice 2: deterministic actuator for the "removing unrequested broken tests is an
     * acceptable resolution" hint — optional, wired by Spring if present. Behind
     * {@code autobuilder.build.quarantine-broken-tests}.
     */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.BrokenTestQuarantine brokenTestQuarantine;

    /**
     * T2-EI (D2): deterministic endpoint-surface query at the completion edge — optional, wired
     * by Spring if present. Behind {@code autobuilder.goal.structure-query-enabled}.
     */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.structure.EndpointSurfaceQuery endpointSurfaceQuery;

    /**
     * T2-EV: the specification's stated per-endpoint response behaviours — optional. Absent, a
     * coverage-injected endpoint keeps only its mapping-exists done-when, i.e. exactly today's
     * behaviour; present, it also carries what the spec says that endpoint must answer.
     */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.structure.SpecEndpointBehaviourQuery specBehaviourQuery;








    /** T4-MD step 4: the current-subgoal pointer and the order it moves in. */
    final GoalSelection current;

    @Setter
    PlanningCallback planningCallback = (ctx, parentId) -> {
        // Default: log and ignore. Return -1 to signal "no planner registered" so that
        // autoCompleteRootIfSatisfied still runs (not the T1-BK dedup-blocked case).
        log.warn("No planning callback defined. Ignoring planInto({})", parentId);
        return -1;
    };





    /** Turns observed gaps into work; see {@link WorkItemIntake}. */
    private final WorkItemIntake workItems = new WorkItemIntake(this);

    /** Whether what a goal closes on holds; see {@link ClosureClaims}. */
    final ClosureClaims closureClaims = new ClosureClaims(this);

    WorkItemIntake workItems() {
        return workItems;
    }

    ClosureClaims closureClaims() {
        return closureClaims;
    }

    /** Manual coverage review, called via REST; see {@link WorkItemIntake#triggerManualCoverageReview()}. */
    public CoverageReviewResult triggerManualCoverageReview() {
        return workItems.triggerManualCoverageReview();
    }

    /** T4-I: work items injected through the closure edge this session, for the convergence brake. */
    public int countClosureEdgeInjections() {
        return workItems.countClosureEdgeInjections();
    }

    /** T4-CY: a behavioural defect observed mid-run, raised as work; see {@link WorkItemIntake}. */
    public boolean injectObservedBehaviouralDefect(String description) {
        return workItems.injectObservedBehaviouralDefect(description);
    }

    /** T4-DW: as above, with the criteria the observation refuted. */
    public boolean injectObservedBehaviouralDefect(String description, List<String> refutedCriteria) {
        return workItems.injectObservedBehaviouralDefect(description, refutedCriteria);
    }

    /** T4-DW: as above, with the claim the gate named for this defect. */
    public boolean injectObservedBehaviouralDefect(String description, List<String> refutedCriteria, String claim) {
        return workItems.injectObservedBehaviouralDefect(description, refutedCriteria, claim);
    }

    /** T4-CZ: requires an application entry point now; see {@link WorkItemIntake#requireEntryPointNow}. */
    public boolean requireEntryPointNow(Map<String, String> outputFiles) {
        return workItems.requireEntryPointNow(outputFiles);
    }

    // T2-BW: monotonically increasing run ID stored on the root goal; advanced once per startup.
    // Every new subgoal is stamped with this value so the budget formula can exclude GIVEN_UP
    // goals from previous sessions without relying on wall-clock timestamps.

    /** T4-EC slice 1: the project's inputs, as the goal commands hold them. */
    public com.walpro.autobuilder.goal.purpose.PurposeService purpose() {
        return commands.purpose();
    }

    /** What this project is for; see {@link com.walpro.autobuilder.goal.purpose.PurposeService#specification(GoalView)}. */
    public String specification() {
        return purpose().specification(rootGoalEntity());
    }

    /** T4-EC slice 3: what the project must do, across every input; the seed's authority is every input's. */
    public com.walpro.autobuilder.goal.purpose.PurposeService requirements() {
        specification();
        return purpose();
    }

    @Override
    public List<String> writtenRequirementLines() {
        return requirements().writtenLines();
    }

    @Override
    public com.walpro.autobuilder.run.goal.InputEvent decidedInput(String goalId) {
        String eventId = getGoalMetadataString(goalId, GoalWorkingState.CONFLICT_ID);
        if (eventId == null || eventId.isBlank()) return null;
        return purpose().event(eventId);
    }

    /**
     * T4-EC slice 3: a further text input, its obligations generated like the seed's and editable like them. A
     * project input brings the obligations it verified instead (slice 4).
     */
    public com.walpro.autobuilder.run.goal.InputEntry addInput(String content, String addedBy) {
        specification();
        var input = purpose().addInput(com.walpro.autobuilder.run.goal.InputEntry.KIND_TEXT, content, addedBy);
        if (seedObligationsGenerator != null) seedObligationsGenerator.ensureFor(content, purpose().obligationsPath(input));
        if (commands.derivedTests != null) commands.derivedTests.ensureFor(specification());
        return input;
    }

    /**
     * T4-EG: a kept import's intent lands in the goal tree as a goal under the root, carrying what closes it, and current
     * unless work is under way; a finished root reopened. The import's own goal tree is NOT hung below it: its goals are
     * unified with the project's ({@code GoalUnifier}), so there is one tree and one root.
     *
     * @return the id of the goal the intent landed as
     */
    public String landIntent(String inputId, String intent, List<String> criteria) {
        // Whether work was under way, as it was before the root reopens. (Before T4-MD step 3 this read could itself
        // close the just-reopened root on its old evidence; reads settle nothing now.)
        GoalEntity current = currentSubGoalEntity();
        GoalEntity root = rootGoalEntity();
        if (root.getStatus() == GoalStatus.COMPLETED || root.getStatus() == GoalStatus.GIVEN_UP) {
            commands.recordGoalDisposition(root, GoalDisposition.REOPENED, List.of(), "New project input");
            goalGraphService.save(root);
            log.info("T4-EC: root goal reset to ACTIVE: an input arrived");
        }
        unanswerableAtClosure = null;
        String id = "goal-" + java.util.UUID.randomUUID();
        // Work under way finishes first: a half-made change is not landed over, and the planner reaches this goal next.
        commands.addSubGoal(id, intent, current == null || current.getStatus() != GoalStatus.ACTIVE, tree.rootId, "planner", null);
        commands.updatePlanning(id, planning -> planning.withInputId(inputId));
        if (!criteria.isEmpty()) commands.setAcceptanceCriteria(id, criteria);
        commands.persist();
        return id;
    }


    /** T4-EG: {@code criteria} added to a goal a kept import's goal was unified with, each banked as met. */
    public void addMetCriteria(String goalId, List<String> criteria) {
        GoalEntity g = tree.goals.get(goalId);
        if (g == null || criteria.isEmpty()) return;
        List<String> all = new ArrayList<>(acceptanceCriteriaOf(g));
        List<String> added = criteria.stream().filter(c -> !all.contains(c)).distinct().toList();
        if (added.isEmpty()) return;
        all.addAll(added);
        Map<Integer, Boolean> bank = getCriteriaPassStatus(g);
        commands.setAcceptanceCriteria(goalId, all);
        // Banked by where each one actually stands: the write may drop a line it will not keep as a criterion.
        commands.saveCriteriaPassStatus(goalId, CriteriaLedger.withMet(acceptanceCriteriaOf(g), added, bank));
        commands.persist();
    }

    /**
     * T4-EC slice 5: every line that states a rule of this project: the obligations and the criteria banked on its goals.
     * A rule an input changes must go from both: field120 was decided for a 200-character title, and closure went on
     * demanding the 120 its own completed goals had banked. T4-EG: a kept import's goals are the project's goals, so
     * their rules count too; only a PENDING import's are not yet the project's.
     */
    public List<String> statedRules() {
        Set<String> out = new LinkedHashSet<>(requirements().obligationsOrClauses());
        var ledger = purpose().ledger();
        for (GoalEntity g : tree.goals.values()) {
            if (g.getPlanning().inputId() != null && ledger.pending(g.getPlanning().inputId())) continue;
            g.getAcceptanceCriteria().forEach(c -> out.add(String.valueOf(c)));
        }
        return new ArrayList<>(out);
    }

    /**
     * What the gate refused is not banked any more. Left true, the early exit took the item as finished every cycle and
     * skipped the agents, the gate refused it every cycle, and nothing could change: 0.4 s cycles on one item until the
     * convergence brake halted the run, with the work undone (field121; three runs of 2026-10-26 before it).
     */
    void unbank(GoalEntity g, List<String> criteria, List<String> refused) {
        commands.saveCriteriaPassStatus(g.getId(), CriteriaLedger.withRefused(criteria, refused, getCriteriaPassStatus(g)));
    }

    /**
     * A cancelled import's goals leave with it: subsumed, so closure's ledger accounts for them.
     *
     * @return the criteria they carried, which stop counting
     */
    public List<String> withdrawGoals(String inputId) {
        List<String> carried = new ArrayList<>();
        for (GoalEntity g : List.copyOf(tree.goals.values())) {
            if (!inputId.equals(g.getPlanning().inputId())) continue;
            carried.addAll(acceptanceCriteriaOf(g));
            if (g.getStatus() == GoalStatus.ACTIVE || g.getStatus() == GoalStatus.COMPLETED) {
                commands.recordGoalDisposition(g, GoalDisposition.SUBSUMED, List.of(), "its import was cancelled");
                goalGraphService.save(g);
            }
        }
        if (current.isStale(selection()) && tree.goals.get(current.id()) != null) current.point(null);
        commands.persist();
        return carried;
    }

    /** T4-EC slice 5: a decided rule as work: under the root, carrying the rule as its criterion; a finished root reopened. */
    public String addDecidedWork(String description, String inputId) {
        return addDecidedWork(description, inputId, null);
    }


    /** T1-GX: as above, the work item carrying the id of the conflict whose decision made it. */
    public String addDecidedWork(String description, String inputId, String conflictId) {
        GoalEntity root = rootGoalEntity();
        if (root.getStatus() == GoalStatus.COMPLETED || root.getStatus() == GoalStatus.GIVEN_UP) {
            commands.recordGoalDisposition(root, GoalDisposition.REOPENED, List.of(), "New decided work");
            goalGraphService.save(root);
        }
        unanswerableAtClosure = null;
        String id = "goal-" + java.util.UUID.randomUUID();
        commands.addSubGoal(id, description, current.id() == null, tree.rootId, "planner", null);
        commands.updatePlanning(id, planning -> planning.withInputId(inputId));
        if (conflictId != null && !conflictId.isBlank()) commands.setGoalMetadataString(id, GoalWorkingState.CONFLICT_ID, conflictId);
        commands.setAcceptanceCriteria(id, List.of(description));
        commands.persist();
        return id;
    }

    public void setCurrentCycleContext(CycleContextData ctx) {
        tree.cycleContext = ctx;
    }

    public CycleContextData getCurrentCycleContext() {
        return tree.cycleContext;
    }

    /**
     * T4-MJ: the goal tree loads from the planner's own record (GoalStack: order, pointer, working state); the journal
     * then puts every goal it holds as committed at the first cycle boundary. The graph is history and a view, read
     * only for a project whose GoalStack is gone -- as the input ledger does (T4-EG).
     */
    @PostConstruct
    public void init() throws IOException {
        var stored = tree.stackFile().read();
        if (stored.isPresent() && stored.get().root() != null) {
            GoalEntity root = stored.get().root();
            this.tree.goals = new LinkedHashMap<>();
            flattenRecursive(root, null); // fills goalMap and sets parentIds
            this.tree.rootId = root.getId();
            String loaded = stored.get().currentSubGoalId();
            if (selection().isActive(loaded)) current.point(loaded);
        } else {
            loadFromGraphWhenTheGoalStackIsGone();
        }

        // Ensure attempt lineage exists for root + current scope (idempotent)
        if (tree.rootId != null) {
            commands.ensureAttemptIdsFor(tree.rootId);
        }
        if (current.id() != null) {
            commands.ensureAttemptIdsFor(current.id());
        }

        // T2-BW: advance planning run ID so this session's GIVEN_UP goals are tracked separately
        // from those in previous runs loaded from the graph.
        initPlanningRunId();

        // T4-MJ: a goal stored under the counters' earlier names keeps its counts.
        for (GoalEntity goal : tree.goals.values()) {
            if (goal.getMetadata() == null) continue;
            boolean renamed = false;
            for (var key : COUNTER_KEYS_BEFORE_2026_12_09.entrySet()) {
                if (!goal.getMetadata().containsKey(key.getKey())) continue;
                goal.getMetadata().putIfAbsent(key.getValue(), goal.getMetadata().remove(key.getKey()));
                renamed = true;
            }
            if (renamed) goalGraphService.save(goal);
        }

        // T4-EC slice 1: a root that predates the input ledger gets its seed entry from its text.
        GoalEntity loadedRoot = rootGoalEntity();
        if (loadedRoot != null) purpose().ensureFor(loadedRoot.getDescription());

        commands.persist();

        if (goalPlannerConfig.isMigrateToGraph()) {
            migrateToGraph();
        }

        logGoalTree();
    }

    private void flattenRecursive(GoalEntity node, String parentId) {
        node.setParentId(parentId);
        tree.goals.put(node.getId(), node);
        for (GoalEntity child : node.getSubGoals()) {
            flattenRecursive(child, node.getId());
        }
    }

    public GoalView getGoalById(String id) {
        return tree.goals.get(id);
    }

    /** The goal itself, for the writers in this package; readers outside it get {@link #getGoalById}. */
    GoalEntity goalEntity(String id) {
        return id != null ? tree.goals.get(id) : null;
    }


    /** Returns an integer counter stored in goal metadata, defaulting to 0 if absent. */
    public int getGoalMetadataInt(GoalView goal, String key) {
        return GoalWorkingState.count(goal, key);
    }

    /** Returns an integer counter stored in goal metadata by goalId, defaulting to 0 if absent or goal not found. */
    public int getGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        return goal != null ? getGoalMetadataInt(goal, key) : 0;
    }

    /** Increments an integer counter in goal metadata and persists the change. */
    public void incrementGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null) return;
        GoalWorkingState.increment(goal, key);
        commands.saveGoalMetadata(goal);
    }








    /**
     * T4-DW: stores the criteria a boot-gate work item was raised from, so the retirement can
     * require those same criteria to be re-probed and pass rather than accepting the absence of a
     * contradiction (which a sweep that judged nothing also produces).
     */
    public void setGoalMetadataStrings(String goalId, String key, List<String> values) {
        if (values == null || values.isEmpty()) return;
        commands.putGoalMetadata(goalId, Map.of(key, List.copyOf(values)));
    }

    /** T4-CC: reads a string flag from goal metadata (null when absent or goal not found). */
    public String getGoalMetadataString(String goalId, String key) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        Object val = goal != null ? goal.getMetadata().get(key) : null;
        return val != null ? val.toString() : null;
    }

    /** T2-EI slice 1b: resets an integer counter in goal metadata to 0 (e.g. on a granted retry). */
    public void resetGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null) return;
        GoalWorkingState.reset(goal, key);
        commands.saveGoalMetadata(goal);
    }

    /** T2-EI: true when the subgoal is an EXTRA-origin augmentation (see {@link #SUBGOAL_ORIGIN_KEY}). */
    public boolean isExtraOriginSubgoal(String goalId) {
        return isExtraForClosure(goalId != null ? tree.goals.get(goalId) : null);
    }

    /**
     * Whether a failed subgoal is let go at closure: its requiredness as decided where its criteria were set (T4-MD
     * D2), never re-read at closure, where a failure could relax it.
     */
    boolean isExtraForClosure(GoalView g) {
        return isExtraOrigin(g);
    }

    /** Increments the merge count for a goal (called by MergeAgent after a successful merge). */
    public void incrementGoalMergeCount(String goalId) {
        incrementGoalMetadataInt(goalId, GoalWorkingState.MERGES);
    }


    /**
     * Records the file paths that were merged for a goal so the planner can surface
     * them as "potentially usable files" in the abandoned-goals backtrace.
     * Duplicate paths are silently ignored; only the filename is stored for readability.
     */
    @SuppressWarnings("unchecked")
    public void recordMergedFiles(String goalId, java.util.Collection<String> paths) {
        if (goalId == null || paths == null || paths.isEmpty()) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        List<String> stored = (List<String>) g.getMetadata().computeIfAbsent(GoalWorkingState.MERGED_FILES, k -> new java.util.ArrayList<>());
        for (String p : paths) {
            if (p == null) continue;
            // Store only the filename portion for readability in prompts
            String name = p.contains("/") ? p.substring(p.lastIndexOf('/') + 1) : p;
            if (!stored.contains(name)) stored.add(name);
        }
        commands.saveGoalMetadata(g);
    }

    /**
     * T1-EI: reproposal — increments {@code reproposals} on a GIVEN_UP goal
     * at most once per cycle (de-duped on {@code lastReproposedCycle}). Returns the
     * new vote count after applying the increment.
     */
    public int countReproposal(String goalId, String cycleName) {
        if (goalId == null) return 0;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return 0;
        Object lastCycle = g.getMetadata().get(GoalWorkingState.LAST_REPROPOSED_CYCLE);
        if (cycleName != null && cycleName.equals(lastCycle)) {
            return getGoalMetadataInt(g, GoalWorkingState.REPROPOSALS);
        }
        int current = getGoalMetadataInt(g, GoalWorkingState.REPROPOSALS);
        int next = current + 1;
        g.getMetadata().put(GoalWorkingState.REPROPOSALS, next);
        if (cycleName != null) {
            g.getMetadata().put(GoalWorkingState.LAST_REPROPOSED_CYCLE, cycleName);
        }
        commands.saveGoalMetadata(g);
        return next;
    }

    /** T1-EI: clear reproposal count after a reactivation (or other reset path). */
    public void clearReproposals(String goalId) {
        if (goalId == null) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        g.getMetadata().remove(GoalWorkingState.REPROPOSALS);
        g.getMetadata().remove(GoalWorkingState.LAST_REPROPOSED_CYCLE);
        commands.saveGoalMetadata(g);
    }


    /** T1-BG/T3-BI: the goal's criteria bank (the ledger's read). */
    public Map<Integer, Boolean> getCriteriaPassStatus(GoalView goal) {
        return CriteriaLedger.results(goal);
    }



    /** T2-BW: the unmet criteria that earn retry budget (the ledger's rule), at least 1. */
    public int countUnmetCriteria(String subGoalId) {
        return CriteriaLedger.unmetForRetryBudget(goalEntity(subGoalId));
    }

    static boolean raisedByClosureGate(GoalEntity g) {
        return com.walpro.autobuilder.run.build.BlockerTypes.originatingGate(g) != null;
    }

    /**
     * T3-BR: Returns true when the subgoal has a non-empty acceptance-criteria list defined
     * in metadata. Used to distinguish criteria-aware subgoals from criteria-less ones in
     * fingerprint-repeat handling (the latter still fall back to T2-CD).
     */
    public boolean hasAcceptanceCriteria(String goalId) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return false;
        Object raw = goal.getAcceptanceCriteria();
        return raw instanceof List<?> l && !l.isEmpty();
    }


    /** T3-BL: the goal declares criteria and every one is banked as met (the ledger's rule). */
    public boolean allCriteriaDefinedAndBanked(String goalId) {
        return CriteriaLedger.allBanked(goalEntity(goalId));
    }



    /**
     * T2-EM: whether {@code goalId} is a structural repair leaf whose named gap is still open —
     * its description is one of {@code EndpointSurfaceQuery}'s work items AND the query
     * definitively reads the demanded endpoint as not yet built. The scope guard consults this
     * before emitting {@code SUBGOAL_SCOPE_MISMATCH}/{@code SCOPE_OUT_OF_SCOPE}: suppressing
     * evaluation/merge on such a leaf disarms the only agent able to close the gap the leaf
     * exists for — the gap IS the scope (run 20: the merge agent was selected 18× with nothing
     * landing while the D2 guard correctly refused closure on the same absent endpoint).
     * Abstains {@code false} on any uncertainty, keeping today's suppression behavior.
     */
    @Override
    public boolean isOpenStructuralRepairLeaf(String goalId) {
        if (endpointSurfaceQuery == null) return false;
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return false;
        var demanded = endpointSurfaceQuery.endpointFromWorkItem(goal.getDescription());
        if (demanded.isEmpty()) return false;
        Map<String, String> output = tree.cycleContext != null ? tree.cycleContext.previousOutput() : null;
        Optional<Boolean> built = endpointSurfaceQuery.isBuilt(demanded.get(), output);
        return built.isPresent() && !built.get();
    }








    /** A goal's acceptance criteria as stated, or empty when it declares none. */
    static List<String> criteriaTextOf(GoalEntity goal) {
        Object raw = goal.getAcceptanceCriteria();
        if (!(raw instanceof List<?> list)) return List.of();
        return list.stream()
                .filter(String.class::isInstance).map(String.class::cast)
                .filter(c -> !c.isBlank())
                .toList();
    }

    /**
     * T1-DG: Loads the {@code planningRunId} from the root goal's metadata into
     * {@link #currentPlanningRunId} without advancing it. The counter is now advanced per planner
     * invocation by {@link #beginPlanningRun()} so each re-plan wave is stamped with a distinct
     * run-id; the root metadata holds the highest run-id used so far so that restarts pick up
     * after the last wave.
     */
    private void initPlanningRunId() {
        if (tree.rootId == null) return;
        GoalEntity root = tree.goals.get(tree.rootId);
        if (root == null) return;
        tree.planningRunId = getGoalMetadataInt(root, GoalWorkingState.PLANNING_RUN);
        log.info("planningRunId loaded from root metadata: {}", tree.planningRunId);
    }

    /**
     * T1-DG: Advances {@link #currentPlanningRunId} by 1 and persists the new value on the root
     * goal so subsequent {@link #addSubGoal} calls stamp every newly-injected subgoal with the
     * fresh run-id. Called by the planner at the entry of each injection wave (initial bootstrap,
     * {@code planInto} re-plan after an exhausted branch, and re-plan via the empty-backlog path).
     * Without this advance, the {@code minPlanningRunId} filter in
     * {@link GoalProgression#autoCompleteRootIfSatisfied()} is a no-op because every direct child shares the same
     * run-id, dilutiug the first-wave completion ratio with later replacement waves.
     */
    public int beginPlanningRun() {
        tree.planningRunId++;
        if (tree.rootId != null) {
            GoalEntity root = tree.goals.get(tree.rootId);
            if (root != null) {
                root.getMetadata().put(GoalWorkingState.PLANNING_RUN, tree.planningRunId);
                try {
                    goalGraphService.save(root);
                } catch (Exception e) {
                    log.debug("Neo4j save of planningRunId on root failed (ignoring): {}", e.getMessage());
                }
            }
        }
        log.info("planningRunId advanced to {}", tree.planningRunId);
        return tree.planningRunId;
    }

    /** T3-BK: the goal's per-criterion fail streaks (the ledger's read). */
    public Map<Integer, Integer> getCriteriaFailStreak(GoalView goal) {
        return CriteriaLedger.failStreaks(goal);
    }

    /** T3-BK: records the goal's fail streaks and saves the goal. */
    public void saveCriteriaFailStreak(String goalId, Map<Integer, Integer> streak) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null) return;
        CriteriaLedger.recordFailStreaks(goal, streak);
        commands.saveGoalMetadata(goal);
    }

    /**
     * T3-BK: Injects one micro-subgoal per unmet criterion as siblings of the graduating subgoal.
     * Each micro-subgoal gets a single-criterion {@code acceptanceCriteria} block so evolution
     * can focus exclusively on that one remaining requirement.
     */
    public Optional<GoalProgressApplicationResult> graduateSubgoal(String graduatingSubGoalId, List<Integer> unmetIndices,
                                                                    List<String> allCriteria) {
        if (unmetIndices == null || unmetIndices.isEmpty() || allCriteria == null) return Optional.empty();
        GoalEntity graduating = tree.goals.get(graduatingSubGoalId);
        if (graduating == null || graduating.getStatus() != GoalStatus.ACTIVE) return Optional.empty();
        String parentId = graduating.getParentId() != null ? graduating.getParentId() : tree.rootId;

        List<String> followUp = new ArrayList<>();
        for (int idx : new LinkedHashSet<>(unmetIndices)) {
            if (idx < 1 || idx > allCriteria.size()) continue;
            String criterionText = allCriteria.get(idx - 1);
            String microGoalId = "micro-" + java.util.UUID.randomUUID();
            String description = "Satisfy remaining criterion: " + criterionText;
            commands.addSubGoal(microGoalId, description, false, parentId, "graduation", null);
            commands.setAcceptanceCriteria(microGoalId, List.of(criterionText), graduating);
            followUp.add(microGoalId);
        }
        if (followUp.isEmpty()) return Optional.empty();
        return Optional.of(commands.transitionToSubsumed(graduating, "Remaining criteria transferred to graduation follow-ups",
                SubsumptionReason.COVERED, GoalDisposition.GRADUATED, followUp));
    }

    

    /**
     * T4-BZ-3 (I6): persists the subgoal-scoped OPEN REQUESTS to goal metadata — the channel
     * carrier of the five formerly-stored scoped signal types (STAGNATION, REPETITION_DETECTED,
     * DIVERGENCE_REQUEST, LOW_CONFIDENCE, SCORE_PLATEAU). Same choreography as
     * {@link #saveSubgoalSignals}: caller pre-filters to scoped kinds; an empty list clears the
     * slot so a consumed request does not resurrect on restore.
     */
    public void saveSubgoalRequests(String goalId, java.util.List<com.walpro.autobuilder.run.ChannelRequest> requests) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return;
        if (requests == null || requests.isEmpty()) {
            if (goal.getMetadata().remove(GoalWorkingState.SUBGOAL_REQUESTS) != null) {
                commands.saveGoalMetadata(goal);
            }
            return;
        }
        Map<String, Map<String, Object>> serializable = new LinkedHashMap<>();
        for (com.walpro.autobuilder.run.ChannelRequest r : requests) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("urgency", r.urgency());
            entry.put("age", r.age());
            entry.put("source", r.source() != null ? r.source() : "");
            if (r.validForCycles() != null) entry.put("validForCycles", r.validForCycles());
            serializable.put(r.kind().name(), entry);
        }
        goal.getMetadata().put(GoalWorkingState.SUBGOAL_REQUESTS, serializable);
        commands.saveGoalMetadata(goal);
    }

    /** T4-BZ-3 (I6): loads the persisted subgoal-scoped open requests; empty if none. */
    public java.util.List<com.walpro.autobuilder.run.ChannelRequest> getSubgoalRequests(GoalView goal) {
        if (goal == null || goal.getMetadata() == null) return java.util.List.of();
        Object raw = goal.getMetadata().get(GoalWorkingState.SUBGOAL_REQUESTS);
        if (!(raw instanceof Map<?, ?> rawMap)) return java.util.List.of();
        java.util.List<com.walpro.autobuilder.run.ChannelRequest> result = new java.util.ArrayList<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            try {
                String typeName = String.valueOf(entry.getKey());
                if (!(entry.getValue() instanceof Map<?, ?> m)) continue;
                double urgency = ((Number) m.get("urgency")).doubleValue();
                int age = ((Number) m.get("age")).intValue();
                Object rawSource = m.get("source");
                String source = rawSource != null ? String.valueOf(rawSource) : "restored";
                Integer validity = m.get("validForCycles") instanceof Number n ? n.intValue() : null;
                result.add(new com.walpro.autobuilder.run.ChannelRequest(
                        SignalType.of(typeName), urgency, source, goal.getId(), age, validity, Map.of()));
            } catch (Exception e) {
                log.warn("Failed to deserialize subgoal request entry '{}': {}", entry.getKey(), e.getMessage());
            }
        }
        return result;
    }

    public GoalView getRootGoal() {
        return rootGoalEntity();
    }

    GoalEntity rootGoalEntity() {
        return tree.goals.get(tree.rootId);
    }


    public AttemptIds ensureAttemptIdsForCurrentScope() {
        String scope = (current.id() != null && !current.id().isBlank()) ? current.id() : tree.rootId;
        return commands.ensureAttemptIdsFor(scope);
    }

    private static String asString(Object o) {
        return (o == null) ? null : String.valueOf(o);
    }

    /**
     * T1-FD slice 1: the current subgoal as the pointer names it, for observers (goal-browser REST, SSE snapshots).
     * On 2026-07-02 an open graph-browser tab drove the old getter's recovery and root closure on http-nio threads,
     * past the system pause, and starved the local model; since T4-MD step 3 no read settles anything.
     */
    public GoalView peekCurrentSubGoal() {
        return current.id() != null ? tree.goals.get(current.id()) : null;
    }

    /**
     * The current subgoal; null while the tree is the root alone or nothing is current. A read: it never moves the
     * pointer or closes the root (T4-MD step 3) -- {@link GoalProgression#settleCurrentSubGoal()} does that, where the cycle asks.
     */
    public GoalView getCurrentSubGoal() {
        return currentSubGoalEntity();
    }

    GoalEntity currentSubGoalEntity() {
        if (tree.goals.size() == 1 && tree.rootId != null && tree.goals.get(tree.rootId).getStatus() == GoalStatus.ACTIVE) {
            return null;
        }
        return current.id() != null ? tree.goals.get(current.id()) : null;
    }



    /**
     * T1-EL: when {@code currentSubGoalId} references a non-ACTIVE goal (COMPLETED, GIVEN_UP,
     * or missing from the goal map), advance the pointer to the next ACTIVE leaf under the
     * root. Returns a {@link SubGoalRepair} record describing the repair when one occurred,
     * or {@code null} when the pointer was already healthy or no root exists.
     *
     * <p>Intended to be called at the start of {@code CycleContextCoordinator.prepareRuntimeContext}
     * before {@link #getCurrentSubGoal()}. Without this guard, a subgoal that was cascade-given-up
     * (or promoted while a stale pointer survived) keeps surfacing in cycle prompts, producing
     * zero-work cycles until other logic eventually rebinds the pointer.
     */
    public SubGoalRepair repairCurrentSubGoalIfStale() {
        GoalSelection.Move move = current.repairIfStale(selection());
        if (move == null) return null;
        if (move.to() != null) commands.ensureAttemptIdsFor(move.to());
        commands.persist();
        log.warn("T1-EL: current_subgoal_repaired oldId={} reason={} -> newId={}", move.from(), move.reason(), move.to());
        return new SubGoalRepair(move.from(), move.to(), move.reason());
    }

    public record SubGoalRepair(String oldId, String newId, String reason) {}

    public void setCurrentSubGoal(String goalId) {
        GoalEntity goal = tree.goals.get(goalId);
        if (goal == null) {
            throw new IllegalArgumentException("No such goal: " + goalId);
        }

        if (goal.getStatus() != GoalStatus.ACTIVE) {
            throw new IllegalStateException("Cannot activate non-active goal: " + goalId + " (status=" + goal.getStatus() + ")");
        }

        if (goal.getType() != GoalType.SUBGOAL) {
            throw new IllegalArgumentException("Current subgoal must be a SUBGOAL: " + goalId);
        }

        current.point(goalId);

        // ensure attempt context for the newly active scope
        commands.ensureAttemptIdsFor(goalId);
        commands.persistPointersToGraph();

        commands.persist();
    }

    /** T4-BE: direct accessor for the active subgoal pointer (callers needing the id without
     * the full {@link GoalEntity}). Null when no subgoal is active. */
    public String getCurrentSubGoalId() {
        return current.id();
    }

    @Override
    public List<GoalView> getRemainingGoals() {
        return List.copyOf(remainingGoalEntities());
    }

    List<GoalEntity> remainingGoalEntities() {
        NextGoalSelection selection = selection();
        return tree.goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE && g.getType() == GoalType.SUBGOAL)
                .filter(g -> !selection.isStaleOrphan(g))
                .toList();
    }

    /**
     * T1-CP: a stale orphan is an ACTIVE subgoal whose parent is GIVEN_UP and whose
     * {@code planningRunId} is older than the current run. Fresh T1-CP replacement goals
     * injected under a GIVEN_UP parent share the current {@link #currentPlanningRunId}
     * and are therefore NOT orphans — they are the intended new work.
     * <p>
     * In practice the cascade in {@link #markGoalGivenUp} eliminates any pre-existing ACTIVE
     * children when a parent is given up, so this filter is a safety net for edge cases.
     */
    @Override
    public List<GoalView> getCompletedGoals() {
        return List.copyOf(completedGoalEntities());
    }

    List<GoalEntity> completedGoalEntities() {
        return tree.goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.COMPLETED)
                .toList();
    }

    public List<GoalView> getAbandonedGoals() {
        return List.copyOf(abandonedGoalEntities());
    }

    List<GoalEntity> abandonedGoalEntities() {
        return tree.goals.values().stream()
                .filter(g -> g.getStatus() == GoalStatus.GIVEN_UP)
                .toList();
    }


    public void markPlannedOnce(String goalId) {
        GoalEntity g = tree.goals.get(goalId);
        if (g != null) {
            g.getMetadata().put(GoalWorkingState.PLANNED_ONCE, true);
            try {
                goalGraphService.save(g);   // properties-only metadata update
            } catch (HttpServerErrorException e) { // ignore server error exceptions for now TODO: think about a potential delay or something else
                log.debug("Neo4j save failed temporarily for goal {} (ignoring for now): {}", goalId, e.getMessage());
            }
            commands.persist();
        }
    }










    /**
     * T4-MJ: the names these counters were stored under before 2026-12-09, read once on load. The first claimed a
     * reset it never had; the others were legal words for planning counts.
     */
    private static final Map<String, String> COUNTER_KEYS_BEFORE_2026_12_09 = Map.of(
            "consecutiveSuppressedEvictions", GoalWorkingState.POSTPONED_GIVE_UPS,
            "rehabilitationVotes", GoalWorkingState.REPROPOSALS,
            "rehabilitationVoteLastCycle", GoalWorkingState.LAST_REPROPOSED_CYCLE,
            "rehabilitationCount", GoalWorkingState.REACTIVATIONS);

    /** Role stamped on residue subgoals created by {@link #rescopeResidueSubGoal}. */
    public static final String VERIFICATION_RESIDUE_ROLE = "verification-residue";

    /**
     * T2-EI: true when the subgoal is an augmentation (EXTRA origin) rather than a top-level requirement.
     * {@link GoalProgression#autoCompleteRootIfSatisfied()} absorbs an extra subgoal's closure failures instead of dooming the root.
     */
    static boolean isExtraOrigin(GoalView g) {
        return g != null && g.getOrigin() == SubgoalOrigin.EXTRA;
    }

    /**
     * T4-BP consumer #4 (2026-06-12): residue re-scope on partial verification. The exhaustion
     * rescue's verification pass produces an exact diagnosis — which criteria hold, which don't —
     * and previously the loop only banked it: the subgoal still went GIVEN_UP and its unmet
     * criteria blocked root closure via the T2-DR ledger (observed 14:45 run: root GIVEN_UP over
     * one subgoal whose unmet residue was "return 404 when book/member missing" — a diagnosis the
     * verifier had already made). Every other diagnosed failure class becomes a work item
     * (compile error → BUILD_FIX, coverage gap → injectCoverageGaps, packaging failure → T4-AN-8);
     * this gives the verification diagnosis the same path.
     *
     * <p>Creates one follow-up subgoal under the exhausted goal's parent carrying exactly the
     * unmet criteria, and transitions the exhausted goal to SUBSUMED/COVERED naming it (banked
     * criteria stay banked; SUBSUMED passes the closure ledger). Bounds: residue goals are never
     * re-scoped themselves (one generation), and a residue description matching a GIVEN_UP goal
     * is not re-proposed (T1-DE dedup). Empty result = caller proceeds with the normal give-up.
     */
    public Optional<String> rescopeResidueSubGoal(String exhaustedGoalId, List<String> unmetCriteria) {
        if (exhaustedGoalId == null || unmetCriteria == null || unmetCriteria.isEmpty()) return Optional.empty();
        GoalEntity g = tree.goals.get(exhaustedGoalId);
        if (g == null) return Optional.empty();
        if (VERIFICATION_RESIDUE_ROLE.equals(g.getRole())) {
            log.info("rescopeResidueSubGoal: {} is already a residue goal — one generation only, proceeding with give-up", exhaustedGoalId);
            return Optional.empty();
        }
        String residueDescription = GoalRescope.residueDescription(g.getDescription());
        if (goalSimilarityService != null
                && goalSimilarityService.countGivenUpMatches(residueDescription) >= GoalSimilarityService.GIVEN_UP_RETRY_LIMIT) {
            log.info("rescopeResidueSubGoal: residue for {} already failed as GIVEN_UP — proceeding with give-up", exhaustedGoalId);
            return Optional.empty();
        }
        String id = "goal-" + UUID.randomUUID();
        String parentId = g.getParentId() != null ? g.getParentId() : tree.rootId;
        commands.addSubGoal(id, residueDescription, true, parentId, VERIFICATION_RESIDUE_ROLE,
                GoalKind.EXECUTABLE);
        commands.setAcceptanceCriteria(id, unmetCriteria, g);
        // Delegated, not merely subsumed: the journal links the original to the goal that now carries its criteria.
        commands.transitionToSubsumed(g, "unmet verified criteria re-scoped into " + id, SubsumptionReason.COVERED,
                GoalDisposition.DELEGATED, List.of(id));
        log.info("T4-BP-4: re-scoped {} unmet criteria of {} into residue subgoal {} (original SUBSUMED)",
                unmetCriteria.size(), exhaustedGoalId, id);
        return Optional.of(id);
    }

    /** Role stamped on per-criterion subgoals created by {@link #divideExhaustedSubGoal}. */
    public static final String DIVIDED_CRITERION_ROLE = "divided-criterion";

    /**
     * T2-EJ: divide an exhausted subgoal's unmet criteria into per-criterion subgoals. The
     * 2026-06-27 reliability batch's one genuine failure was a REQUIRED subgoal ("Implement POST
     * /loans endpoint") bundling five behaviour rules as one block — the model satisfied none of
     * the five across four retries, so it went GIVEN_UP and doomed the root. Finer per-rule
     * subgoals are independently attemptable and their progress is bankable; this extends the
     * T4-BP-4 residue path (some-pass) to the 0-pass-but-divisible case.
     *
     * <p>Bounds: needs at least two DISTINCT unmet criteria (a single criterion has nothing to
     * split), one division level only (divided/residue goals are never divided again), and a
     * child description matching a GIVEN_UP goal is not re-proposed (T1-DE dedup). Children
     * inherit the exhausted goal's REQUIRED/EXTRA origin explicitly — {@code addSubGoal}'s
     * origin rule would stamp them EXTRA (injected role), and the slice-1a closure would then
     * absorb their failures, letting the root complete with the divided behaviour still missing.
     * Empty result = caller proceeds with the normal give-up.
     */
    public List<String> divideExhaustedSubGoal(String exhaustedGoalId, List<String> unmetCriteria) {
        if (exhaustedGoalId == null || unmetCriteria == null) return List.of();
        GoalEntity g = tree.goals.get(exhaustedGoalId);
        if (g == null) return List.of();
        if (DIVIDED_CRITERION_ROLE.equals(g.getRole()) || VERIFICATION_RESIDUE_ROLE.equals(g.getRole())) {
            log.info("divideExhaustedSubGoal: {} has role {} — one division level only, proceeding with give-up",
                    exhaustedGoalId, g.getRole());
            return List.of();
        }
        List<String> distinct = GoalRescope.criteriaToDivide(unmetCriteria);
        if (distinct.isEmpty()) return List.of();

        String parentId = g.getParentId() != null ? g.getParentId() : tree.rootId;
        List<String> childIds = new ArrayList<>();
        for (String criterion : distinct) {
            String description = GoalRescope.dividedDescription(g.getDescription(), criterion);
            if (goalSimilarityService != null
                    && goalSimilarityService.countGivenUpMatches(description) >= GoalSimilarityService.GIVEN_UP_RETRY_LIMIT) {
                log.info("divideExhaustedSubGoal: criterion already failed as GIVEN_UP, not re-proposing: {}", criterion);
                continue;
            }
            String id = "goal-" + UUID.randomUUID();
            commands.addSubGoal(id, description, childIds.isEmpty(), parentId, DIVIDED_CRITERION_ROLE,
                    GoalKind.EXECUTABLE);
            commands.setAcceptanceCriteria(id, List.of(criterion), g);
            childIds.add(id);
        }
        if (childIds.isEmpty()) {
            log.info("divideExhaustedSubGoal: no criterion of {} survived the dedup guard — proceeding with give-up",
                    exhaustedGoalId);
            return List.of();
        }
        commands.transitionToSubsumed(g, "unmet criteria divided into per-criterion subgoals " + childIds,
                SubsumptionReason.COVERED, GoalDisposition.DELEGATED, childIds);
        log.info("T2-EJ: divided {} unmet criteria of {} into {} per-criterion subgoals {} (original SUBSUMED)",
                distinct.size(), exhaustedGoalId, childIds.size(), childIds);
        return childIds;
    }





    /**
     * Reads the per-criterion binding stamp. A criterion with no entry is SPEC — the
     * conservative default for pre-gate goals, abstained classifications, and disabled runs.
     */
    boolean isAuthoredCriterion(GoalEntity g, int oneBasedIndex) {
        // T3-CC slice 2: the read moved to CriteriaBinding when the observability readout became
        // its fifth caller. This stays as the in-class name the four closure-side sites use.
        return CriteriaBinding.isAuthored(g, oneBasedIndex);
    }

    /**
     * T2-EV: the done-when for a coverage-injected endpoint work item.
     *
     * <p>Until now this was solely "a request mapping for X exists" — deliberate, because a
     * description embedding "no mapping exists" becomes unconfirmable once the work lands. But it
     * meant an endpoint that arrived through the coverage path acquired <b>no behavioural
     * requirement at all</b>, and the loop implements what a criterion names. Measured in run
     * {@code 2026-07-27_20-33-22}: the only two criteria mentioning {@code /members} in the whole
     * run were the two mapping-exists items, and {@code POST /members} with a missing name has
     * failed the behaviour smoke in three of three scored runs.
     *
     * <p>The mapping criterion stays first — it is the item's own done-when and the thing that
     * retires it. The specification's stated statuses for that endpoint follow, so the behaviour
     * is required from the moment the endpoint is, and is executable by the criterion probes.
     * Silent when the spec states nothing for it: no invented expectations.
     */
    // T2-FL: the coverage item's done-when, owned here as parts so the criterion that STATES it
    // and the read that RECOGNISES it are built from the same strings. Two spellings of one
    // template is how a matcher silently stops matching what a generator emits.
    static final String MAPPING_EXISTS_PREFIX = "A request mapping for ";
    static final String MAPPING_EXISTS_SUFFIX = " exists in the application sources";

    /**
     * T2-FL: the endpoint a criterion demands the mere EXISTENCE of, or empty when the criterion
     * is not that template.
     *
     * <p>Inverting a template this class owns, never parsing prose ([[feedback-string-consumption-path]]
     * governs control flow, and this is control flow). The same discipline as
     * {@code EndpointSurfaceQuery.endpointFromWorkItem}, and for the same reason: a criterion that
     * merely resembles this one must not be read as it.
     */
    Optional<com.walpro.autobuilder.structure.Endpoint>
            endpointWhoseExistenceIsDemanded(String criterion) {
        if (criterion == null || endpointSurfaceQuery == null) return Optional.empty();
        return endpointWhoseExistenceIsDemanded(criterion, endpointSurfaceQuery);
    }

    /**
     * The template inversion itself, public so an offline readout (the criterion parse report)
     * asks THIS question rather than re-deriving it — one home for one predicate.
     */
    public static Optional<com.walpro.autobuilder.structure.Endpoint>
            endpointWhoseExistenceIsDemanded(String criterion,
                    com.walpro.autobuilder.structure.EndpointSurfaceQuery surfaceQuery) {
        if (criterion == null || surfaceQuery == null) return Optional.empty();
        String text = criterion.strip();
        if (!text.startsWith(MAPPING_EXISTS_PREFIX) || !text.endsWith(MAPPING_EXISTS_SUFFIX)) {
            return Optional.empty();
        }
        String middle = text.substring(MAPPING_EXISTS_PREFIX.length(),
                text.length() - MAPPING_EXISTS_SUFFIX.length()).strip();
        var declared = surfaceQuery.declaredInSpec(middle);
        // Exactly one endpoint, and the template's whole middle must be it — a criterion naming
        // two is not this template however much of it matches.
        return declared.size() == 1 ? Optional.of(declared.iterator().next()) : Optional.empty();
    }


    /**
     * T4-CU: every SPEC-bound acceptance criterion in the tree, for execution against the running
     * artifact at the completion edge.
     *
     * <p>AUTHORED criteria are excluded for the same reason they never join the completion-
     * verification set: the loop must not block its own closure on a requirement it invented and
     * the specification never made. Ordering follows the tree so the criteria of earlier subgoals
     * are exercised first, which is also the order in which their state was built.
     */
    /**
     * T4-CY: the SPECIFICATION's own stated requirements only — no goal-tree criteria.
     *
     * <p>The mid-run self-check must use this, not {@link #specBoundBehaviouralCriteria()}. That
     * one appends every criterion in the tree, which on run {@code 2026-07-28_23-16-15} meant
     * <b>73 and 77 requirements</b> per observation, each costing an LLM probe-synthesis call:
     * the two checks took <b>29.5 and 14.9 minutes</b> of a 90-minute run, the LLM circuit breaker
     * tripped, and the run managed 11 cycles. The tree's criteria are also the wrong input —
     * {@code skipped=71} of 77, because fine-grained plans write criteria about internal structure
     * rather than observable behaviour.
     *
     * <p>The spec-derived set is small (11 for this project's specification), stable across the
     * run, and independent of how the planner decomposed — so after the first observation the
     * synthesis cache covers all of it and later checks cost only the boot and the HTTP calls.
     */
    /**
     * T2-FL: what the per-cycle observation should ASK — the specification's own requirements plus
     * the questions the open work items are waiting on an answer to.
     *
     * <p><b>The gap this closes, measured on run {@code 2026-09-22_15-59-33}.</b> The self-check
     * was handed {@link #specDerivedRequirements} alone, so the probe spent that run asking
     * seventeen questions the specification stated and none of the eleven its four ACTIVE leaves
     * stated. Two of those leaf claims — {@code GET /members/{} → 200} and
     * {@code POST /loans/{}/return → 200} — are not derivable from the specification's prose at
     * all, because a success status stated once for every resource does not attach to a path the
     * way an error status does. The artifact served both, all run, and nothing ever asked.
     *
     * <p><b>Deduplicated by CLAIM, not by prose</b>, which is where the budget comes from: an
     * author and a specification state one requirement in two spellings, and probing both spends
     * two launches on one question. On that run's inputs the union of 17 specification
     * requirements and 11 leaf criteria is 16 distinct claims.
     *
     * <p><b>Claim-bearing requirements come first</b> so that the observation cap — which exists
     * to stop a pathological list consuming a run — trims what cannot be judged rather than what
     * can. A requirement no parser can read is still passed along, because the probe may yet
     * contradict it and that is evidence of a different kind; it simply does not get to displace
     * a question that has an answer.
     */
    public List<String> requirementsWorthObserving() {
        List<String> specDerived = specDerivedRequirements();
        if (exercisableCriterionQuery == null) return specDerived;

        GoalEntity root = rootGoalEntity();
        String specText = specification();

        List<String> candidates = new ArrayList<>(specDerived);
        for (GoalEntity leaf : remainingGoalEntities()) {
            if (getSubGoals(leaf.getId()).stream().anyMatch(c -> c.getStatus() == GoalStatus.ACTIVE)) continue;
            candidates.addAll(criteriaTextOf(leaf));
        }

        List<String> answerable = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        Set<String> seenClaims = new LinkedHashSet<>();
        Set<String> seenText = new LinkedHashSet<>();
        for (String candidate : candidates) {
            if (!seenText.add(candidate)) continue;
            Optional<String> claim = exercisableCriterionQuery.claimOf(candidate, specText);
            if (claim.isEmpty()) {
                unreadable.add(candidate);
            } else if (seenClaims.add(claim.get())) {
                answerable.add(candidate);
            }
        }
        List<String> merged = new ArrayList<>(answerable);
        merged.addAll(unreadable);
        if (merged.size() != specDerived.size()) {
            // Says what this IS: the question set assembled for whatever observation follows. It
            // is NOT a record that one happened — the supplier runs before the self-check's own
            // abstention checks, so on run 2026-09-23_02-16-41 two of the first four emissions
            // were followed by "no behavioural observation this interval — the last compile probe
            // was COMPILE_ERROR". The earlier wording said "observing", which would have let a
            // later reader count preparations and report them as askings
            // ([[feedback-activity-not-progress]]).
            log.info("T2-FL: requirement set assembled — {} to ask, {} distinct claim(s) from the specification and the open work items, {} unreadable (the specification alone stated {}); whether they are asked is the self-check's next line",
                    merged.size(), answerable.size(), unreadable.size(), specDerived.size());
        }
        return merged;
    }

    /**
     * T4-EK: whether this project's seed was EARNED -- written from what was found on a project the loop did not build,
     * every line resting on criteria that carry the exercise that earned them, and confirmed by the operator.
     *
     * <p>Such a seed is verified by those criteria, run as stored, and is NOT read again for requirements. Reading its
     * wording is lossy (field, firestarter 2026-11-10: "GET /loans?memberId={id} returns 200" was probed as a bare
     * GET /loans -- the route reader drops the query -- answered 400, and the loop rewrote the imported code to make
     * the parameter optional; a literal id copied from an exercise became work), and it is redundant: every line of it
     * already has its exact check. A line the operator added is a goal of its own and worked on as one.
     */
    public boolean seedIsEarned() {
        try {
            var seed = purpose().ledger().seed();
            return seed != null && com.walpro.autobuilder.run.goal.InputEntry.BY_REVERSE_ENGINEERING.equals(seed.addedBy());
        } catch (RuntimeException e) {
            return false;
        }
    }

    public List<String> specDerivedRequirements() {
        List<String> out = new ArrayList<>();
        String spec = specification();
        if (specBehaviourQuery == null || spec == null || seedIsEarned()) {
            return out;
        }
        var stated = specBehaviourQuery.statedBehaviours(spec);
        for (var entry : stated.entrySet()) {
            out.addAll(specBehaviourQuery.criteriaFor(entry.getKey(), entry.getValue()));
        }
        return out;
    }

    public List<String> specBoundBehaviouralCriteria() {
        List<String> out = new ArrayList<>();
        // T2-EV: the specification's own stated per-endpoint statuses, supplied directly rather
        // than via any goal's criteria. This is where they belong — a requirement has to be
        // PROBEABLE, not OWNED by a work item, and attaching them to the coverage items instead
        // stopped those items ever closing (see coverageItemCriteria). Independent of how the
        // planner decomposed, so reach does not collapse on fine-grained plans: run 14-42-19
        // wrote 132 criteria of which only 7 were readable as assertions.
        String spec = specification();
        if (specBehaviourQuery != null && spec != null && !seedIsEarned()) {
            var stated = specBehaviourQuery.statedBehaviours(spec);
            for (var entry : stated.entrySet()) {
                out.addAll(specBehaviourQuery.criteriaFor(entry.getKey(), entry.getValue()));
            }
        }
        for (GoalEntity g : allGoalEntities()) {
            Object raw = g.getAcceptanceCriteria();
            if (!(raw instanceof List<?> l)) continue;
            for (int i = 0; i < l.size(); i++) {
                Object c = l.get(i);
                if (c != null && !isAuthoredCriterion(g, i + 1)) out.add(c.toString());
            }
        }
        return out;
    }

    /**
     * T3-BH: stores the plan rationale in the parent goal's metadata and re-persists.
     * Called by PlannerAgent after injecting a batch of subgoals when PlanRationale: was emitted.
     */
    public void setPlanRationale(String goalId, String rationale) {
        if (rationale == null || rationale.isBlank()) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        commands.redefine(List.of(GoalCommands.Redefinition.of(g).planning(planning -> planning.withRationale(rationale))));
        commands.persist();
        try {
            goalGraphService.save(g);
        } catch (HttpServerErrorException e) {
            log.debug("Neo4j plan-rationale update failed for goal {} (ignoring): {}", goalId, e.getMessage());
        }
    }

    /**
     * T3-BH: reads the plan rationale from a goal's metadata.
     * Returns null when no rationale has been stored.
     */
    public String getPlanRationale(GoalView goal) {
        return goal == null ? null : goal.getPlanning().rationale();
    }




    /**
     * Guard-friendly scope switch:
     * - no exceptions
     * - only switches to ACTIVE SUBGOAL
     * - persists pointers to graph + JSON snapshot
     */
    public boolean activateSubGoal(String subGoalId, String reason) {
        if (subGoalId == null || subGoalId.isBlank()) return false;

        GoalEntity g = tree.goals.get(subGoalId);
        if (g == null) {
            log.warn("activateSubGoal: unknown goalId={} (reason={})", subGoalId, reason);
            return false;
        }

        if (g.getType() != GoalType.SUBGOAL) {
            log.warn("activateSubGoal: goalId={} is not SUBGOAL (type={}) (reason={})",
                    subGoalId, g.getType(), reason);
            return false;
        }

        if (g.getStatus() != GoalStatus.ACTIVE) {
            log.warn("activateSubGoal: goalId={} is not ACTIVE (status={}) (reason={})",
                    subGoalId, g.getStatus(), reason);
            return false;
        }

        if (Objects.equals(current.id(), subGoalId)) {
            log.debug("activateSubGoal: already active goalId={} (reason={})", subGoalId, reason);
            return true;
        }

        current.point(subGoalId);

        // ensure lineage context exists for this scope
        commands.ensureAttemptIdsFor(subGoalId);

        // graph-primary pointer update
        commands.persistPointersToGraph();

        // JSON snapshot (derived)
        commands.persist();

        log.info("Activated subgoal: {} (reason={})", subGoalId, reason);
        return true;
    }








    /**
     * Bank every defined acceptance-criterion index as {@code true} for {@code goalId}.
     * No-op when the goal has no criteria. Idempotent — replaces any existing partial-true map.
     */
    /**
     * T4-CU: optional closure-claim verifier. Absent in unit tests and wherever the target is one
     * no implementation understands, in which case closure behaves exactly as it did before.
     */
    @Setter
    @Autowired(required = false)
    ClosureClaimVerifier closureClaimVerifier;

    /** T4-DY slice B: repeated closure refusals are reported to the stuck layer; optional in narrow tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.build.StuckReporter stuckLayer;

    /**
     * T4-CU: one home for "a closure gate refused, and this is what it refused on".
     *
     * <p>Eleven gates block root or subgoal closure and every one of them reported it with a
     * {@code log.warn} alone — no event, no graph record. So the question "which gate refused this
     * closure, and on what" could only be answered by a regex over an archived log, which is why
     * the refusal rate went 25 runs without being measured at all. The counted event is the
     * actuator's prerequisite: it names the gate, so a run says which gate is doing the blocking
     * rather than leaving a reader to grep for eleven different sentences.
     *
     * <p>{@code criteria} is empty for a gate that does not judge criteria, and for a criteria
     * refutation nothing could attribute — see {@link ClaimRefutation}.
     */
    void recordClosureRefusal(String gate, String goalId, String reason, List<String> criteria) {
        // T4-DY slice B: the same refusal again is a stuck observation -- keyed by what was refused
        // and why, in words the evolution prompt can carry (no goal id, no gate name).
        if (stuckLayer != null && reason != null) {
            GoalEntity refused = tree.goals.get(goalId);
            String what = refused != null && refused.getDescription() != null
                    ? refused.getDescription().strip().replaceAll("\\s+", " ") : "the goal";
            if (what.length() > 160) what = what.substring(0, 160) + "...";
            String why = reason.strip().replaceAll("\\s+", " ");
            if (why.length() > 400) why = why.substring(0, 400) + "...";
            stuckLayer.report(com.walpro.autobuilder.run.StuckObservation.Source.CLOSURE_REFUSAL,
                    "closing '" + what + "' was refused: " + why, criteria == null ? List.of() : criteria);
        }
        if (commands.behaviourLogger == null) return;
        commands.behaviourLogger.closureRefused(
                tree.cycleContext != null ? tree.cycleContext.cycleName() : null,
                gate, goalId, reason, criteria == null ? List.of() : criteria);
    }
















    private final Set<String> pendingGoalGraphProjections = new HashSet<>();

    /**
     * T4-MJ: the journal is the source of every goal it holds; a goal it does not hold yet -- an older project's, the
     * first time its journal opens -- is imported once. A goal the journal already holds is never written back from
     * here: a view behind the journal (an interrupted projection) would overwrite the committed definition.
     */
    public synchronized void importGoalsTheJournalLacks() throws IOException {
        var held = new HashMap<String, GoalLifecycleCommands.CommittedGoal>();
        for (var committed : journalGoals.committedGoals(tree.goals.values())) held.put(committed.source(), committed);
        // A goal the journal recorded before it held planning (envelope schema 1) takes the view's planning once.
        var lacking = tree.goals.values().stream().filter(goal -> !held.containsKey(goal.getId())
                || held.get(goal.getId()).planning().equals(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE)
                && !goal.getPlanning().equals(com.walpro.autobuilder.kernel.domain.goal.GoalPlanning.NONE)).toList();
        if (!lacking.isEmpty()) journalGoals.define(lacking);
    }

    /**
     * Repairs the graph and GoalStack view from the journal after a committed decision or an interrupted projection:
     * each goal's wording, declared criteria, kind, parent and status are the journal's (T4-MJ).
     */
    public synchronized void recoverJournalGoals() throws IOException {
        var goals = journalGoals.committedGoals(tree.goals.values());
        if (goals.isEmpty()) return;

        boolean restoredActiveWork = false;
        for (var published : goals) {
            if (published.root()) tree.rootId = published.source();
            GoalEntity goal = tree.goals.get(published.source());
            if (published.status() == GoalStatus.ACTIVE && !published.root()
                    && (goal == null || goal.getStatus() != GoalStatus.ACTIVE)) restoredActiveWork = true;
            if (goal == null) {
                var type = published.root() ? GoalType.GOAL : GoalType.SUBGOAL;
                goal = new GoalEntity(published.source(), published.description(), "planner", type, published.parent());
                tree.goals.put(published.source(), goal);
                pendingGoalGraphProjections.add(published.source());
            }
            if (GoalEntityMapping.applyCommittedDefinition(goal, published)) pendingGoalGraphProjections.add(published.source());
            if (moveUnderCommittedParent(goal, published.parent())) pendingGoalGraphProjections.add(published.source());
            if (GoalEntityMapping.applyCommittedStatus(goal, published)) pendingGoalGraphProjections.add(published.source());
        }

        boolean changed = !pendingGoalGraphProjections.isEmpty();
        for (String id : pendingGoalGraphProjections) goalGraphService.save(tree.goals.get(id));
        for (String id : pendingGoalGraphProjections) {
            String parent = tree.goals.get(id).getParentId();
            if (parent != null) goalGraphService.setParent(id, parent);
        }
        if (current.id() == null ? restoredActiveWork : !selection().isActive(current.id())) {
            String to = getRootGoal().getStatus() == GoalStatus.ACTIVE ? current.toFirstActiveLeaf(selection()) : null;
            if (to == null) current.point(null);
            if (to != null) commands.ensureAttemptIdsFor(to);
            commands.persistPointersToGraph();
            changed = true;
        }
        if (changed) commands.persist();
        pendingGoalGraphProjections.clear();
    }

    /** T4-MJ: puts the goal under the parent the journal records; whether it moved. */
    private boolean moveUnderCommittedParent(GoalEntity goal, String parentId) {
        if (parentId == null || parentId.equals(goal.getParentId()) || !tree.goals.containsKey(parentId)) return false;
        GoalEntity previous = goal.getParentId() == null ? null : tree.goals.get(goal.getParentId());
        if (previous != null) previous.getSubGoals().removeIf(child -> child.getId().equals(goal.getId()));
        GoalEntity parent = tree.goals.get(parentId);
        if (parent.getSubGoals().stream().noneMatch(child -> child.getId().equals(goal.getId()))) parent.getSubGoals().add(goal);
        goal.setParentId(parentId);
        return true;
    }








    public List<GoalView> getAllGoals() {
        return List.copyOf(tree.goals.values());
    }

    List<GoalEntity> allGoalEntities() {
        return List.copyOf(tree.goals.values());
    }

    /**
     * T4-I (root-scoped slice): number of COMPLETED subgoals that carried at least one merge.
     * This is the convergence measure the planner cannot reset by renaming or re-decomposing
     * work — completed goals stay completed, and the merge requirement means each one
     * represents accepted work that stuck on disk.
     */
    public int countCompletedSubgoalsWithMerges() {
        // T4-I measure, extended 2026-06-12: a completion counts as real convergence progress
        // when it is backed by EITHER a merge of its own OR fully-verified banked criteria.
        // Rescue-promoted subgoals (work landed under siblings; criteria verified against the
        // output by T4-BP) carry no mergeCount — under the merge-only measure the brake fired
        // at 20:00:01 in the same second a 3/3-verified promotion landed (count frozen at 8
        // despite observation-backed completions accruing). Verified-banked criteria are exactly
        // the planner-unfakeable observation the measure exists to count.
        return (int) tree.goals.values().stream()
                .filter(g -> g.getType() == GoalType.SUBGOAL)
                .filter(g -> g.getStatus() == GoalStatus.COMPLETED)
                .filter(g -> getGoalMetadataInt(g, GoalWorkingState.MERGES) > 0
                        || ClosureEvaluator.criteriaMet(g, getCriteriaPassStatus(g)))
                .count();
    }

    public void migrateToGraph() {
        log.info("Migrating goals from JSON to Neo4j...");
        int migrated = 0;
        for (GoalEntity g : tree.goals.values()) {
            try {
                goalGraphService.save(g);
                if (g.getParentId() != null && !g.getParentId().isBlank()) {
                    goalGraphService.setParent(g.getId(), g.getParentId());
                }
                migrated++;
            } catch (Exception e) {
                log.error("Failed to migrate goal: {}", g.getId(), e);
            }
        }
        commands.persistPointersToGraph();
        log.info("Migration completed. {} goals written to graph database.", migrated);
    }

    /**
     * T4-DQ blocker 1: put the goal tree back the way it was at a fold cut point.
     *
     * <p>Two things move, and they are different. STATUS comes back from the fold — the log
     * remembers what each goal was before it was overwritten, which is precisely what mutating in
     * place destroyed. EXISTENCE is the other half and the easier one to miss: a goal the planner
     * thought of after the cut point had not been thought of yet in the restored state, so it is
     * rewound OUT — recorded as {@link GoalTransition.Kind#REMOVED} in the log and tombstoned in
     * the graph rather than deleted, because the history stays append-only and the graph browser
     * should still be able to see that the goal was once planned.
     *
     * <p>The rewind's own writes are themselves appended, tagged {@link GoalTransition.Kind#REWOUND}
     * so the log distinguishes "the loop decided this" from "a rewind put this back". Nothing here
     * rewrites an earlier line.
     *
     * @param statuses         the fold's status per goal at the cut point
     * @param existing         the goals that existed at the cut point
     * @param restoredSubGoalId the pointer as of the checkpoint, re-resolved if it is no longer valid
     * @return how many goals were restored, and how many were rewound out
     */
    public synchronized RewindResult restoreGoalStateAsOf(Map<String, GoalStatus> statuses,
                                                          java.util.Set<String> existing,
                                                          String restoredSubGoalId) {
        return restoreGoalStateAsOf(statuses, existing, restoredSubGoalId, null);
    }

    /**
     * T4-DQ follow-up: the same restore, also moving the ROOT to the one the checkpoint recorded.
     *
     * <p>Within a run the root never changes, so nothing needed to restore it. Across a lineage it
     * is a different goal, and the fold removes the live root because it is not among the goals
     * that existed at the cut — leaving the pointer aimed at a goal the map no longer holds. The
     * loop then threw {@code Parent goal not found: <live root>} on its first tick after a rewind
     * that had reported one divergence (2026-09-14). The checkpoint has always carried
     * {@code rootGoalId}; the restore simply never read it.
     */
    public synchronized RewindResult restoreGoalStateAsOf(Map<String, GoalStatus> statuses,
                                                          java.util.Set<String> existing,
                                                          String restoredSubGoalId,
                                                          String restoredRootGoalId) {
        int restored = 0;
        int removed = 0;
        java.util.List<String> toRemoveIds = new java.util.ArrayList<>();
        commands.rewindInProgress = true;
        try {
            java.util.List<String> toRemove = new java.util.ArrayList<>();
            for (String id : tree.goals.keySet()) {
                if (existing != null && !existing.isEmpty() && !existing.contains(id)) toRemove.add(id);
            }
            toRemoveIds.addAll(toRemove);
            for (String id : toRemove) {
                GoalEntity g = tree.goals.remove(id);
                if (g != null && commands.goalTransitionLog != null) {
                    commands.goalTransitionLog.append(id, g.getStatus() != null ? g.getStatus().name() : null,
                            g.getStatus() != null ? g.getStatus().name() : GoalStatus.ACTIVE.name(),
                            GoalTransition.Kind.REMOVED, currentCycleName(), "rewound out — planned after the cut point");
                }
                removed++;
            }
            if (!toRemove.isEmpty() && goalGraphService != null) {
                try {
                    goalGraphService.markRewoundOut(toRemove, currentCycleName());
                } catch (Exception e) {
                    log.warn("T4-DQ: could not tombstone {} rewound-out goals in the graph: {}",
                            toRemove.size(), e.getMessage());
                }
            }

            // A goal that existed at the cut point and has since been pruned from the live tree has
            // to come BACK, or the fold only ever shrinks: it can remove what was planned after the
            // checkpoint and is powerless over what was deleted after it. The transition log knows
            // such a goal existed but not what it said, so the text comes from the graph, which
            // keeps goal nodes rather than deleting them. Without this, a rewind — and especially a
            // cross-run one, where more has had time to be pruned — silently restores a smaller
            // tree than the one it claims to be returning to.
            // The set to resurrect is EXISTENCE, not status. `foldOver` adds every goal it sees to
            // `existing` but only records a status when the transition carries one, so a goal that
            // existed at the cut point and never changed status appears in one set and not the
            // other. Resurrecting over `statuses` alone therefore restored a strict subset while
            // removal was already gated on `existing` — the fold could delete a goal it was unable
            // to bring back. Seen on the first cross-lineage rewind (2026-09-14): tree restored,
            // 17 goals rewound out, 1 status restored, and the loop left with no current subgoal
            // at all. Union, so the two halves of the same fold agree.
            java.util.Set<String> toResurrect = new java.util.LinkedHashSet<>();
            if (existing != null) toResurrect.addAll(existing);
            if (statuses != null) toResurrect.addAll(statuses.keySet());

            int resurrected = 0;
            if (goalGraphService != null) {
                for (String id : toResurrect) {
                    if (tree.goals.containsKey(id)) continue;
                    try {
                        GoalEntity fromGraph = goalGraphService.findById(id).orElse(null);
                        if (fromGraph == null) continue;
                        tree.goals.put(id, fromGraph);
                        resurrected++;
                    } catch (Exception e) {
                        log.debug("T4-DQ: could not restore pruned goal {} from the graph: {}",
                                id, e.getMessage());
                    }
                }
                if (resurrected > 0) {
                    log.info("T4-DQ: restored {} goal(s) that existed at the cut point and had since "
                            + "been pruned from the live tree.", resurrected);
                }
            }

            if (statuses != null) {
                for (Map.Entry<String, GoalStatus> entry : statuses.entrySet()) {
                    GoalEntity g = tree.goals.get(entry.getKey());
                    if (g == null || entry.getValue() == null) continue;
                    GoalStatus before = g.getStatus();
                    if (before == entry.getValue()) continue;
                    GoalEntityMapping.applyRewoundStatus(g, entry.getValue());
                    if (commands.goalTransitionLog != null) {
                        commands.goalTransitionLog.append(g.getId(), before != null ? before.name() : null,
                                entry.getValue().name(), GoalTransition.Kind.REWOUND,
                                currentCycleName(), "rewound to the checkpoint's fold");
                    }
                    if (goalGraphService != null) {
                        try {
                            goalGraphService.save(g);
                        } catch (Exception e) {
                            log.debug("T4-DQ: graph save during rewind failed for {}: {}", g.getId(), e.getMessage());
                        }
                    }
                    restored++;
                }
            }

            // Move the root BEFORE resolving the leaf: firstActiveLeaf walks down from
            // rootGoalId, so a stale root would search a tree that is no longer there.
            if (restoredRootGoalId != null && tree.goals.containsKey(restoredRootGoalId)) {
                if (!restoredRootGoalId.equals(this.tree.rootId)) {
                    log.info("T4-DQ: root goal moved {} -> {} by the rewind (the checkpoint's own root).",
                            this.tree.rootId, restoredRootGoalId);
                }
                this.tree.rootId = restoredRootGoalId;
            } else if (restoredRootGoalId != null) {
                log.warn("T4-DQ: the checkpoint's root [{}] is not in the restored goal map — leaving "
                        + "the root at [{}] rather than pointing at a goal that is not there.",
                        restoredRootGoalId, this.tree.rootId);
            }

            if (selection().isActive(restoredSubGoalId)) current.point(restoredSubGoalId);
            else current.toFirstActiveLeaf(selection());
        } finally {
            commands.rewindInProgress = false;
        }

        commands.lastObservedStatus.clear();
        for (GoalEntity g : tree.goals.values()) commands.lastObservedStatus.put(g.getId(), g.getStatus());
        commands.persistPointersToGraph();
        commands.persist();
        log.info("T4-DQ: goal state rewound — {} statuses restored, {} goals rewound out, currentSubGoalId={}",
                restored, removed, current.id());
        return new RewindResult(restored, removed, current.id(), new java.util.HashSet<>(toRemoveIds));
    }

    /**
     * T4-KO: the same restore for a project whose goals the journal holds. The journal is brought back first (see
     * {@link GoalLifecycleCommands#restoreStatusesTo}), then the planner's own records from the fold, and last the
     * planner takes every status the journal now commits to -- the planner may be stricter than the journal, never
     * looser, so a goal the journal keeps open is open here too.
     */
    public synchronized RewindResult restoreGoalStateAt(long journalRevision, String point,
                                                        Map<String, GoalStatus> statuses,
                                                        java.util.Set<String> existing,
                                                        String restoredSubGoalId,
                                                        String restoredRootGoalId) throws IOException {
        int journalChanged = journalGoals.restoreStatusesTo(journalRevision, point);
        RewindResult planner = restoreGoalStateAsOf(statuses, existing, restoredSubGoalId, restoredRootGoalId);
        recoverJournalGoals();
        // The pointer is resolved again once the statuses are the journal's: the point's own subgoal, when it is open.
        GoalEntity wanted = restoredSubGoalId == null ? null : tree.goals.get(restoredSubGoalId);
        if (wanted != null && wanted.getStatus() == GoalStatus.ACTIVE && !restoredSubGoalId.equals(current.id())) {
            current.point(restoredSubGoalId);
            commands.persistPointersToGraph();
            commands.persist();
        }
        log.info("T4-KO: {} goal(s) restored in the journal to their status at revision {}", journalChanged, journalRevision);
        return new RewindResult(planner.statusesRestored(), planner.goalsRewoundOut(), current.id(),
                planner.rewoundOutIds());
    }

    /** What {@link #restoreGoalStateAsOf} did; {@code rewoundOutIds} are the goals planned after the point. */
    public record RewindResult(int statusesRestored, int goalsRewoundOut, String currentSubGoalId,
                               java.util.Set<String> rewoundOutIds) {
        public RewindResult {
            rewoundOutIds = rewoundOutIds == null ? java.util.Set.of() : java.util.Set.copyOf(rewoundOutIds);
        }

        public RewindResult(int statusesRestored, int goalsRewoundOut, String currentSubGoalId) {
            this(statusesRestored, goalsRewoundOut, currentSubGoalId, java.util.Set.of());
        }
    }

    private String currentCycleName() {
        return tree.cycleContext != null ? tree.cycleContext.cycleName() : null;
    }

    /** A project whose GoalStack is gone: its goals as the graph recorded them, written to a new GoalStack. */
    private void loadFromGraphWhenTheGoalStackIsGone() {
        try {
            List<GoalEntity> graphGoals = goalGraphService.findAll();
            if (graphGoals.isEmpty()) return;
            this.tree.goals = graphGoals.stream().collect(Collectors.toMap(
                    GoalEntity::getId, g -> g, (a, b) -> a, LinkedHashMap::new
            ));

            Optional<GoalGraphState> stateOpt = goalGraphService.getState();

            // --- ROOT GOAL ---
            String inferredRoot = graphGoals.stream()
                    .filter(g -> g.getType() == GoalType.GOAL)
                    .filter(g -> g.getParentId() == null || g.getParentId().isBlank())
                    .findFirst()
                    .map(GoalEntity::getId)
                    .orElse(null);

            this.tree.rootId = stateOpt
                    .map(GoalGraphState::rootGoalId)
                    .filter(tree.goals::containsKey)
                    .orElse(inferredRoot);

            // --- CURRENT SUBGOAL ---
            if (stateOpt.isPresent()) {
                // IMPORTANT: null means exhausted — preserve it
                String storedCurrent = stateOpt.get().currentSubGoalId();

                if (storedCurrent == null) {
                    current.point(null);
                } else if (selection().isActive(storedCurrent)) {
                    current.point(storedCurrent);
                } else {
                    // Pointer invalid → fallback
                    current.toFirstActiveLeaf(selection());
                }
            } else {
                // No SystemState at all → legacy fallback
                current.toFirstActiveLeaf(selection());
            }

            // Persist authoritative pointers back (normalizes state)
            commands.persistPointersToGraph();

            // Snapshot to JSON (derived)
            tree.stackFile().startOver();
            commands.persist();

            log.info("T4-MJ: GoalStack was missing -- the goal tree was read from the graph and written back to it");

        } catch (Exception e) {
            log.error("Failed to sync goal stack from Neo4j", e);
        }
    }







    /** T2-EH: reads a subgoal's declared acceptance criteria as a string list (empty when none). */
    static List<String> acceptanceCriteriaOf(GoalEntity g) {
        Object raw = g.getAcceptanceCriteria();
        if (!(raw instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>(l.size());
        for (Object o : l) {
            if (o != null) out.add(o.toString());
        }
        return out;
    }

    /** T4-EC: what the inputs in force say to use and the tree does not, each as a line for the work item that fixes it. */
    List<com.walpro.autobuilder.goal.IntentCheck.Missing> inputTypesUnused() {
        Map<String, String> tree = outputNow();
        if (tree == null) return List.of();
        Set<String> startClasses = com.walpro.autobuilder.build.RunnableJarGuarantee.startClasses(tree);
        List<com.walpro.autobuilder.goal.IntentCheck.Missing> out = new ArrayList<>();
        for (var input : purpose().ledger().kept()) {
            String dir = "meta/inputs/" + input.id();
            try {
                if (!fileService.exists(dir + com.walpro.autobuilder.goal.IntentUse.USES_FILE)) continue;
                List<String> named = fileService.readFile(dir + com.walpro.autobuilder.goal.IntentUse.USES_FILE).lines().filter(l -> !l.isBlank()).toList();
                Set<String> placed = fileService.readFile(dir + "/placed.txt").lines().collect(java.util.stream.Collectors.toSet());
                out.addAll(com.walpro.autobuilder.goal.IntentCheck.missing(input.content(), named, placed, tree, startClasses,
                        path -> typeAsItWas(dir, path, input.addedAt()),
                        inputComparison == null ? null : this::stillDoneCached,
                        line -> log.info("T1-GV: {} ({})", line, input.id())));
            } catch (IOException e) {
                log.warn("T4-EC: what {} says to use is unreadable ({}) -- not checked", input.id(), e.getMessage());
            }
        }
        return out;
    }

    /** T1-GV: asks whether what a removed type did is still done; optional, absent in plain unit tests. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.goal.InputComparison inputComparison;

    /** T1-GV: verdicts by question -- closure is checked again and again on a tree that has not changed. */
    private final Map<String, com.walpro.autobuilder.goal.InputComparison.StillDoneVerdict> stillDoneVerdicts =
            new java.util.concurrent.ConcurrentHashMap<>();

    private com.walpro.autobuilder.goal.InputComparison.StillDoneVerdict stillDoneCached(
            String type, String intent, String original, Map<String, String> code) {
        String key = type + "\n" + java.util.Objects.hashCode(intent) + "\n" + original.hashCode() + "\n" + code.hashCode();
        var cached = stillDoneVerdicts.get(key);
        if (cached != null) return cached;
        var verdict = inputComparison.stillDone(type, intent, original, code);
        // An unreadable answer is asked again next time rather than kept.
        if (verdict.verdict() != com.walpro.autobuilder.goal.InputComparison.StillDone.UNKNOWN) {
            stillDoneVerdicts.put(key, verdict);
        }
        return verdict;
    }

    /**
     * T1-GV: a type the intent named, as it was brought -- the copy its import kept
     * ({@code meta/inputs/<id>/uses/<path>}), or, for an import made before copies were kept, the EARLIEST archived tree
     * after the import that has it. Not the newest: a later change may have written a different class under the same
     * name (data/gradient-flower-field: run 2 recreated {@code RainbowFrame} at 22:38 as a delegate to another main).
     * Null when neither has it.
     */
    private String typeAsItWas(String inputDir, String path, java.time.Instant importedAt) {
        try {
            String kept = inputDir + com.walpro.autobuilder.goal.IntentUse.USES_COPY_DIR + path;
            if (fileService.exists(kept)) return fileService.readFile(kept);
            String archive = com.walpro.autobuilder.run.checkpoint.CheckpointRecord.ARCHIVE_DIR;
            if (!fileService.exists(archive)) return null;
            long since = importedAt == null ? 0 : importedAt.toEpochMilli();
            List<String> cycles = fileService.listSubfolders(archive).stream()
                    .map(p -> p.getFileName().toString())
                    .filter(c -> cycleMillis(c) >= since)
                    .sorted(java.util.Comparator.comparingLong(GoalPlannerService::cycleMillis)).toList();
            for (String cycle : cycles) {
                String candidate = archive + "/" + cycle + "/" + path;
                if (fileService.exists(candidate)) return fileService.readFile(candidate);
            }
        } catch (IOException e) {
            log.debug("T1-GV: {} as it was is unreadable ({})", path, e.getMessage());
        }
        return null;
    }

    /** A cycle id's time ({@code cycle-<millis>}); 0 for any other name, so it sorts first and never passes a bound. */
    static long cycleMillis(String cycleId) {
        try {
            return Long.parseLong(cycleId.substring(cycleId.lastIndexOf('-') + 1));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** T6-U: set when closure was refused only for a line no kept test answers; the run halts on it. */
    volatile String unanswerableAtClosure;

    /** T6-U: why the root cannot close in this run, when the only thing left is a line no kept test answers. */
    public Optional<String> unanswerableAtClosure() {
        return Optional.ofNullable(unanswerableAtClosure);
    }

    void refuseClosureUnrepairable(String gate, String detail) {
        log.warn("T4-DK: root closure REFUSED by {} — {}; the repair work item deduplicates against "
                + "an already GIVEN_UP item, so the requirement is unmet and unfixable this cycle. "
                + "Not completing; the exhaustion ladder owns the terminal.", gate, detail);
    }

    /**
     * The output tree as it is on disk now -- what a closure-time check judges.
     *
     * <p>The cycle's context holds the tree as the cycle FOUND it ({@code previousOutput}, read once at its start).
     * A subgoal merged in this cycle and the root closure that follows it in the same cycle then judged code that
     * no longer existed: cashbook run 2026-10-21_00-53-24 merged Ledger.java at 00:55:34, and the closure 18 seconds
     * later showed the verifier only the files of the cycle's start -- no Ledger.java -- logged "evidence=complete",
     * and refused six criteria the merged class met (13/13, the whole suite green), so the run ground at the
     * completion edge until it was stopped. By the time anything closes, a candidate not accepted has been rolled
     * back and an accepted one merged, so the tree on disk is the tree as merged. Falls back to the cycle's view when
     * the tree cannot be read (or reads empty).
     */
    public Map<String, String> outputNow() {
        Map<String, String> atStart = tree.cycleContext != null ? tree.cycleContext.previousOutput() : null;
        try {
            Map<String, String> now = fileService.readFolderContentsResolved(fileService.resolveSecurePath("output"));
            return now == null || now.isEmpty() ? atStart : now;
        } catch (Exception e) {
            log.debug("closure view: output unreadable ({}) -- the cycle's view stands", e.getMessage());
            return atStart;
        }
    }




    /** Adds the gaps under the root with planningRunId 0, so they become the new first-wave minimum. */
    List<String> createFirstWaveWork(List<String> descriptions) {
        int savedRunId = this.tree.planningRunId;
        this.tree.planningRunId = 0;
        try {
            return commands.addSubGoalsBatch(descriptions, tree.rootId, true, "coverage-retro", null);
        } finally {
            this.tree.planningRunId = savedRunId;
        }
    }

    void requestReplanForCoverage() {
        if (tree.cycleContext != null) {
            tree.cycleContext = tree.cycleContext.issueRequest(
                    com.walpro.autobuilder.run.ChannelRequest.of(
                            BasicSignals.REPLAN_REQUESTED, 1.0, "coverage-retro",
                            com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));
        }
    }

    boolean isDescendantOf(GoalEntity g, String ancestorId) {
        String parent = g.getParentId();
        while (parent != null) {
            if (parent.equals(ancestorId)) return true;
            GoalEntity p = tree.goals.get(parent);
            if (p == null) break;
            parent = p.getParentId();
        }
        return false;
    }

    public List<GoalView> getSubGoals(String parentId) {
        return List.copyOf(subGoalEntities(parentId));
    }

    List<GoalEntity> subGoalEntities(String parentId) {
        return selection().children(parentId);
    }

    /** How the next goal is chosen, over the tree as it is now. */
    NextGoalSelection selection() {
        return tree.order();
    }

    /**
     * T1-ET Part B: true iff the subtree rooted at {@code goalId} contains no ACTIVE goal
     * other than {@code goalId} itself. Used by T3-BL's criteria-banked early-exit guard to
     * refuse the fast path on parents whose banked criteria came from child merges but whose
     * leaves are still ACTIVE — otherwise the cycle ends without running any agent (zero-work
     * loop documented in T1-ET Part B's filing). Unknown goal → true (vacuously, nothing to
     * keep us from the fast path).
     */
    public boolean hasNoActiveDescendants(String goalId) {
        if (goalId == null) return true;
        for (GoalEntity child : subGoalEntities(goalId)) {
            if (child.getStatus() == GoalStatus.ACTIVE) return false;
            if (!hasNoActiveDescendants(child.getId())) return false;
        }
        return true;
    }

    /**
     * T1-DD tertiary: walks every COMPLETED node and warns if any direct child is ACTIVE.
     * The primary guard inside {@link #markGoalCompleted(String, String)} prevents new
     * violations; this hook surfaces regressions if a future code path bypasses the guard.
     * Returns the count of violating nodes (0 in a healthy tree).
     */
    public int assertGoalTreeIntegrity() {
        int violations = 0;
        for (GoalEntity g : tree.goals.values()) {
            if (g.getStatus() != GoalStatus.COMPLETED) continue;
            long activeChildren = getSubGoals(g.getId()).stream()
                    .filter(c -> c.getStatus() == GoalStatus.ACTIVE)
                    .count();
            if (activeChildren > 0) {
                log.warn("T1-DD: tree integrity violation goalId={} status=COMPLETED activeChildren={}",
                        g.getId(), activeChildren);
                if (commands.behaviourLogger != null) {
                    String cycleId = tree.cycleContext != null ? tree.cycleContext.cycleName() : "unknown";
                    commands.behaviourLogger.guardViolated(cycleId, "T1-DD",
                            "tree integrity violation: goalId=" + g.getId() + " COMPLETED with " + activeChildren + " ACTIVE children");
                }
                violations++;
            }
        }
        return violations;
    }

    public void logGoalTree() {
        GoalEntity root = rootGoalEntity();
        if (root == null) {
            log.warn("No root goal defined.");
            return;
        }
        logGoalRecursive(root, 0);
    }

    private void logGoalRecursive(GoalEntity goal, int depth) {
        String indent = "  ".repeat(depth);
        log.info("{}- [{}] {}", indent, goal.getStatus(), goal.getDescription());
        for (GoalEntity sub : subGoalEntities(goal.getId())) {
            logGoalRecursive(sub, depth + 1);
        }
    }

    public void pruneCompletedBranches() {
        log.info("Pruning completed branches...");

        Set<String> toPrune = new HashSet<>();

        for (GoalEntity g : tree.goals.values()) {
            if (g.getStatus() != GoalStatus.ACTIVE) {
                List<GoalEntity> children = subGoalEntities(g.getId());
                boolean noActiveChildren = children.stream().noneMatch(child -> child.getStatus() == GoalStatus.ACTIVE);
                if (noActiveChildren) {
                    toPrune.add(g.getId());
                }
            }
        }

        for (String id : toPrune) {
            GoalEntity g = tree.goals.get(id);
            if (g != null && g.getParentId() != null) {
                GoalEntity parent = tree.goals.get(g.getParentId());
                if (parent != null) {
                    parent.getSubGoals().removeIf(sg -> sg.getId().equals(id));
                }
            }
            tree.goals.remove(id);
        }

        log.info("Pruned {} completed branches.", toPrune.size());
        commands.persist();
    }


}
