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
import com.walpro.autobuilder.model.GoalProgressState;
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
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import com.walpro.autobuilder.build.ClosureClaimVerifier;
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














    /**
     * T2-EI: true when the subgoal is an augmentation (EXTRA origin) rather than a top-level requirement.
     * {@link GoalProgression#autoCompleteRootIfSatisfied()} absorbs an extra subgoal's closure failures instead of dooming the root.
     */
    static boolean isExtraOrigin(GoalView g) {
        return g != null && g.getOrigin() == SubgoalOrigin.EXTRA;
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
