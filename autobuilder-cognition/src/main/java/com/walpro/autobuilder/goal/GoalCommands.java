package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalKind;
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.SubgoalOrigin;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.protocol.RequirementPhrasingNormalizer;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * T4-MD steps 2 and 8: the one path that creates a goal or changes its definition, status or working state, and the
 * one place the tree is saved. A change is shown to the journal first, as the goal would read after it, and applied
 * to the tree only once the journal has committed it: a refused change is never visible in the tree, not even while
 * the journal decides. Before the project's journal exists, the journal admits every change and the tree's own
 * records are the store.
 *
 * <p>A goal's definition is its wording, parent, declared criteria, origin and planning -- typed fields a goal's
 * working state (its metadata map) cannot hold. Working state is written here too, without the journal. Saving
 * ({@link #persist}) writes the goal stack file, reports each status change once (behaviour event, transition log,
 * merge session) and tells the live view.
 *
 * <p>Judgments stay with their callers: whether a goal is done or must be given up is {@link GoalProgression}'s,
 * whether the root may close {@link ClosureEvaluator}'s. What a change needs to be decided here -- a subgoal's
 * requiredness (D2) -- it reads itself: the specification from {@link com.walpro.autobuilder.goal.purpose.PurposeService}.
 */
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the last status seen of each goal, so a change is reported once (seeded silently from the tree), and "
                + "whether a rewind is writing; the goals themselves are the tree's")
public class GoalCommands {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GoalCommands.class);

    private final GoalLifecycleCommands journal;

    private final GoalTree tree;

    private final GoalSelection current;

    private final GoalGraphService goalGraphService;

    private final com.walpro.autobuilder.goal.purpose.PurposeService purpose;

    /** The project's inputs; the one the planner and the closure read too. */
    com.walpro.autobuilder.goal.purpose.PurposeService purpose() {
        return purpose;
    }

    private final GoalPlannerConfigProperties goalPlannerConfig;

    private static final String META_ATTEMPT_ID = "activeAttemptId";

    private static final String META_PARENT_ATTEMPT_ID = "parentAttemptId";

    private static final int DEFAULT_MAX_NEW_SUBGOALS = 8;

    private static final int DEFAULT_MIN_CHARS = 12;

    @Setter
    @Autowired(required = false)
    BehaviourLogger behaviourLogger;

    /** T4-BT: criteria-traceability required/extra classification, read for requiredness (D2); optional. */
    @Setter
    @Autowired(required = false)
    SpecTraceability specTraceability;

    /** Spec-grounding of authored criteria (run 19); optional. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.agent.evaluation.CriteriaGroundingService criteriaGroundingService;

    /** T4-CQ: writes the seed's obligations file when a root goal is set; optional. */
    @Setter
    @Autowired(required = false)
    private SeedObligationsGenerator seedObligationsGenerator;

    /** T6-U: the tests written from the requirements' wording; optional. */
    @Setter
    @Autowired(required = false)
    DerivedTests derivedTests;

    /** T5-BO: tells the live goal view the tree changed ({@link GoalTreePersistedEvent}); absent in plain unit tests. */
    @Setter
    @Autowired(required = false)
    org.springframework.context.ApplicationEventPublisher applicationEventPublisher;

    /**
     * T4-DQ blocker 1: the append-only goal-status history. Optional so the many unit tests that
     * construct this service by hand need no stub; without it goal state is exactly as
     * un-rewindable as it was before, which is the honest degradation.
     */
    @Setter
    @Autowired(required = false)
    GoalTransitionLog goalTransitionLog;

    /** T4-EC slice 4: optional -- inert unless the target records a merge session. */
    @Setter
    @Autowired(required = false)
    GoalTreeObserver mergeSessionMirror;

    /**
     * T4-DQ: true only while {@link GoalTreeSync#restoreGoalStateAsOf} is writing, so the chokepoint's own
     * diff does not double-append the same reversion the rewind already recorded as REWOUND.
     */
    boolean rewindInProgress;

    // T5-I: shadow of each goal's last persisted status, diffed in persist() to emit
    // goal_status_changed from ONE home regardless of which mutation path flipped the status.
    final Map<String, GoalStatus> lastObservedStatus = new HashMap<>();

    public GoalCommands(GoalLifecycleCommands journal, GoalTree tree, GoalGraphService goalGraphService,
                        com.walpro.autobuilder.goal.purpose.PurposeService purpose,
                        GoalPlannerConfigProperties goalPlannerConfig) {
        this.journal = journal;
        this.tree = tree;
        this.current = tree.current;
        this.goalGraphService = goalGraphService;
        this.purpose = purpose;
        this.goalPlannerConfig = goalPlannerConfig;
    }

    // ---- creating goals ----

    public void addInitialGoal(String id, String description) {
        addInitialGoal(id, description, "seed-file");
    }

    /** @param addedBy who gave the seed, recorded on its input: {@code seed-file}, {@code operator}, ... */
    public void addInitialGoal(String id, String description, String addedBy) {
        GoalEntity g = new GoalEntity(id, description, "system", GoalType.GOAL, null);
        tree.goals.put(g.getId(), g);
        tree.rootId = g.getId();

        // write node + state to graph as authoritative
        goalGraphService.save(g);
        persistPointersToGraph();

        persist();
        purpose().recordSeed(description, addedBy);
        ensureSeedObligations(description);
    }

    public void resetInitialGoal(String id, String description) {
        resetInitialGoal(id, description, "seed-file");
    }

    /** @param addedBy who gave the seed, recorded on its input: {@code seed-file}, {@code reset}, ... */
    public void resetInitialGoal(String id, String description, String addedBy) {
        tree.goals.clear();
        GoalEntity g = new GoalEntity(id, description, "system", GoalType.GOAL, null);
        // T2-BW: seed run ID so subgoals added after reset share run 1 and GIVEN_UP goals
        // created in the same test session are correctly counted by the budget formula.
        tree.planningRunId = 1;
        g.getMetadata().put(GoalWorkingState.PLANNING_RUN, tree.planningRunId);
        tree.goals.put(g.getId(), g);
        tree.rootId = g.getId();
//        currentSubGoalId = g.getId();

        // write node + state to graph as authoritative
        goalGraphService.save(g);
        persistPointersToGraph();

        persist();
        purpose().recordSeed(description, addedBy);
        ensureSeedObligations(description);
    }

    /**
     * T4-CQ: every way a root goal is set (seed bootstrap, reset, an operator's {@code /goal}) comes
     * through the two methods above, so this is the one place the obligations file is generated.
     * Keyed to the text exactly as the root holds it, which is what the file's seed hash is read
     * against.
     */
    void ensureSeedObligations(String rootDescription) {
        if (seedObligationsGenerator != null) seedObligationsGenerator.ensureFor(rootDescription);
        // T6-U: the tests of the lines marked gate: derived-test, written from their wording before any code changes.
        if (derivedTests != null) derivedTests.ensureFor(rootDescription);
    }

    public void addSubGoal(String id, String description, boolean setAsCurrent) {
        addSubGoal(id, description, setAsCurrent, tree.rootId);
    }

    public void addSubGoal(String id, String description, boolean setAsCurrent, String parentId) {
        addSubGoal(id, description, setAsCurrent, parentId, "planner", null);
    }

    public void addSubGoal(
            String id,
            String description,
            boolean setAsCurrent,
            String parentId,
            String role,
            GoalKind kind
    ) {
        GoalEntity parent = tree.goals.get(parentId);
        if (parent == null) {
            throw new IllegalArgumentException("Parent goal not found: " + parentId);
        }
        // T4-FK: a subgoal added under a COMPLETED parent re-opens that parent (and the ancestors above it), so the
        // T1-DD state "COMPLETED with ACTIVE children" is never created. Re-open, not refuse: completing a root's last
        // child completes the root, and work added afterwards -- the planner's next item, a project input kept after
        // the goal is done (T4-EC) -- belongs under it (GoalPlannerServiceStatusEventTest, ProjectInputServiceTest).
        // reactivateGoal clears the completed time and resolution and saves each re-opened goal to the graph.
        // Written by Autobuilder in carry-through attempt 2026-11-24_15-26-06 (T4-FK#34); landed with reactivateGoal.
        if (parent.getStatus() == GoalStatus.COMPLETED) {
            log.info("T4-FK: re-opening COMPLETED parent [{}] before adding subgoal [{}]", parentId, id);
            reactivateGoal(parentId);
        }
        // T1-CP: allow injection under a GIVEN_UP parent so that replacement subgoals
        // are nested under the stagnated subgoal rather than promoted to root level.
        // Promoting to root inflates the root's direct-child denominator and makes the
        // completion ratio unreachable when multiple replan rounds occur.
        if (parent.getStatus() == GoalStatus.GIVEN_UP) {
            log.warn("addSubGoal: parent [{}] is GIVEN_UP — allowing fresh injection under dead parent (T1-CP replacement nesting)", parentId);
        }

        // T2-EB: descriptions double as the single verification requirement on criteria-less
        // goals — a defect-statement phrasing inverts that check. Creation is the one home
        // for the requirement-form invariant (same rationale as the BUILD_FIX stamp below).
        String normalizedDescription = RequirementPhrasingNormalizer.normalize(description);
        boolean rephrased = description != null && !description.equals(normalizedDescription);
        if (rephrased) {
            log.info("T2-EB: normalized defect-statement description for [{}]: '{}' -> '{}'",
                    id, description, normalizedDescription);
        }

        Map<String, Object> subGoalMeta = new HashMap<>();
        // T2-BW: stamp the current planning run so the global budget can exclude goals
        // created in prior sessions when they are later given up.
        subGoalMeta.put(GoalWorkingState.PLANNING_RUN, tree.planningRunId);
        // T2-EB: keep the original phrasing for provenance when a rewrite occurred.
        if (rephrased) {
            subGoalMeta.put("normalizedFrom", description);
        }
        // The planner prompt instructs a "[BUILD_FIX]" description prefix but planner-created
        // subgoals never carried the metadata tag the rest of the system filters on
        // (BlockerSubgoalInjector stamps it only on its own injections) — observed 2026-06-11
        // when GoalConsolidationService folded a planner-created BUILD_FIX subgoal its
        // metadata-based exclusion couldn't see. Creation is the one home for the tag.
        GoalPlanning planning = GoalPlanning.NONE;
        if (normalizedDescription != null && normalizedDescription.trim().startsWith(BlockerTypes.BUILD_FIX_DESCRIPTION_PREFIX)) {
            planning = planning.withWorkItem(GoalPlanning.WorkItem.EMPTY.withBlockerType(BlockerTypes.BUILD_FIX));
        }
        GoalEntity subGoal = new GoalEntity(id, normalizedDescription, role != null ? role : "planner", GoalType.SUBGOAL,
                GoalStatus.ACTIVE, Instant.now(), parentId, subGoalMeta);
        subGoal.setKind(kind);

        // The journal admits the new goal before the tree, GoalStack or the graph show it.
        // T4-MD D2: required or optional from the specification, not from where the goal is created (T2-EI's
        // position rule is gone). With no criteria yet the description is the requirement; the criteria, when set,
        // decide again (redefine), before any work on the goal.
        GoalView asCreated = GoalView.revised(subGoal, subGoal.getDescription(), parentId, List.of(), null, planning);
        create(subGoal, ClosureEvaluator.requiredness(asCreated, traceability(asCreated)), planning);

        // ensure parent attempt exists first (so child can link to it)
        ensureAttemptIdsFor(parentId);
        ensureAttemptIdsFor(id);

        if (setAsCurrent) {
            current.point(id);
            persistPointersToGraph();
        }

        persist(); // TODO: persist is also called by the ensure methods, maybe deduplicate this

        try {
            // Graph writes:
            // 1) properties-only upsert
//            goalGraphService.save(parent);
            goalGraphService.save(subGoal);

            // 2) explicit topology operation (no longer hidden inside save())
            goalGraphService.setParent(subGoal.getId(), parentId);
        } catch (HttpServerErrorException e) { // ignore server error exceptions for now TODO: think about a potential delay or something else
            log.debug("Neo4j save failed temporarily for goal {} (ignoring for now): {}", subGoal.getId(), e.getMessage());
        }
    }

    /**
     * Batch helper: adds all sanitized subgoals under parentId.
     * The first accepted entry can become current if setFirstAsCurrent is true.
     */
    public List<String> addSubGoalsBatch(
            List<String> rawDescriptions,
            String parentId,
            boolean setFirstAsCurrent,
            String role,
            GoalKind kind
    ) {
        List<String> sanitized = sanitizeProposedSubGoals(rawDescriptions);
        if (sanitized.isEmpty()) return List.of();

        List<String> createdIds = new ArrayList<>();
        boolean first = true;

        for (String desc : sanitized) {
            String id = "goal-" + java.util.UUID.randomUUID();
            boolean setAsCurrent = setFirstAsCurrent && first;

            addSubGoal(id, desc, setAsCurrent, parentId, role, kind);

            createdIds.add(id);
            first = false;
        }

        return createdIds;
    }

    public List<String> sanitizeProposedSubGoals(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();

        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();

        for (String s : raw) {
            String cleaned = normalizeGoalText(s);
            if (cleaned == null) continue;

            // local (within-batch) exact de-dup
            if (!seen.add(cleaned)) continue;

            out.add(cleaned);
            if (out.size() >= DEFAULT_MAX_NEW_SUBGOALS) break;
        }

        return out;
    }

    String normalizeGoalText(String s) {
        if (s == null) return null;

        String cleaned = s
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ")
                .trim();

        if (cleaned.isBlank()) return null;
        if (cleaned.length() < DEFAULT_MIN_CHARS) return null;

        String lc = cleaned.toLowerCase(Locale.ROOT);

        // Drop obvious junk/meta
        if (lc.startsWith("as an ai")) return null;
        if (lc.equals("fix") || lc.equals("improve") || lc.equals("refactor")) return null;

        return cleaned;
    }

    /**
     * Creates {@code goal}, built but not yet in the tree, with its origin and planning: the journal admits its
     * definition, then it joins.
     */
    void create(GoalEntity goal, SubgoalOrigin origin, GoalPlanning planning) {
        goal.setOrigin(origin);
        goal.setPlanning(planning);
        var proposed = new ArrayList<GoalView>(tree.goals.values());
        proposed.add(goal);
        submit(proposed, "new goal " + goal.getId());
        tree.goals.put(goal.getId(), goal);
    }

    // ---- changing a definition ----

    /**
     * A proposed change to one goal's definition: its wording, parent, declared criteria, origin and planning. A null
     * part is left as it is.
     */
    record Redefinition(GoalEntity goal, String description, String parentId, List<String> criteria,
                        SubgoalOrigin origin, GoalPlanning planning) {

        static Redefinition of(GoalEntity goal) {
            return new Redefinition(goal, null, null, null, null, null);
        }

        Redefinition wording(String value) {
            return new Redefinition(goal, value, parentId, criteria, origin, planning);
        }

        Redefinition parent(String value) {
            return new Redefinition(goal, description, value, criteria, origin, planning);
        }

        Redefinition criteria(List<String> value) {
            return new Redefinition(goal, description, parentId, value, origin, planning);
        }

        Redefinition origin(SubgoalOrigin value) {
            return new Redefinition(goal, description, parentId, criteria, value, planning);
        }

        Redefinition planning(GoalPlanning value) {
            return new Redefinition(goal, description, parentId, criteria, origin, value);
        }

        /** The planning as {@code change} makes it of the goal's current one (or of the one already proposed). */
        Redefinition planning(UnaryOperator<GoalPlanning> change) {
            return planning(change.apply(planning != null ? planning : goal.getPlanning()));
        }

        /** The goal as it would read after the change. */
        GoalView proposed() {
            return GoalView.revised(goal, description != null ? description : goal.getDescription(),
                    parentId != null ? parentId : goal.getParentId(),
                    criteria != null ? criteria : goal.getAcceptanceCriteria(),
                    origin != null ? origin : goal.getOrigin(),
                    planning != null ? planning : goal.getPlanning());
        }

        private void apply() {
            if (description != null) goal.setDescription(description);
            if (parentId != null) goal.setParentId(parentId);
            if (criteria != null) goal.setAcceptanceCriteria(criteria);
            if (origin != null) goal.setOrigin(origin);
            if (planning != null) goal.setPlanning(planning);
        }
    }

    /** Admits definition changes and applies them; a goal whose status the journal changed (a reopen) is saved. */
    void redefine(List<GoalCommands.Redefinition> changes) {
        saveStatusChanges(admitRedefinitions(changes.stream().map(this::withRequiredness).toList()));
    }

    /**
     * T4-MD D2: a definition change carries the subgoal's requiredness as the specification decides it
     * ({@link ClosureEvaluator#requiredness}). It may tighten at any time (a gate stamp arriving after the criteria);
     * it relaxes only with new criteria on a goal nobody has worked on yet -- never because work failed
     * ([[feedback-decide-requiredness-before-the-outcome]]). A goal derived from another carries that goal's criteria
     * stamps, not its requiredness: it is required when one of its own criteria is stated.
     */
    GoalCommands.Redefinition withRequiredness(GoalCommands.Redefinition change) {
        GoalEntity g = change.goal();
        if (g.getType() != GoalType.SUBGOAL) return change;
        GoalView proposed = change.proposed();
        SubgoalOrigin decided = ClosureEvaluator.requiredness(proposed, traceability(proposed));
        // A goal recorded without an origin is required, as the journal maps it.
        boolean requiredNow = g.getOrigin() != SubgoalOrigin.EXTRA;
        if (requiredNow && (change.criteria() == null || !beforeAnyWork(g))) decided = SubgoalOrigin.REQUIRED;
        if (decided != g.getOrigin()) {
            log.info("T4-MD D2: subgoal [{}] is {} ({})", g.getId(), decided, g.getDescription());
        }
        return change.origin(decided);
    }

    /** T4-BT's reading of the specification for one goal, or UNKNOWN without one. */
    SpecTraceability.Binding traceability(GoalView goal) {
        return specTraceability == null ? SpecTraceability.Binding.UNKNOWN : specTraceability.classify(specification(), goal);
    }

    /** Nothing recorded of work on the goal yet: still ACTIVE, no merge, no stagnation, no banked result, never reopened. */
    boolean beforeAnyWork(GoalEntity g) {
        if (g.getStatus() != GoalStatus.ACTIVE) return false;
        for (String key : List.of(GoalWorkingState.MERGES, GoalWorkingState.STAGNATING_CYCLES, GoalWorkingState.POSTPONED_GIVE_UPS,
                GoalWorkingState.CLOSURE_EDGE_REOPENS, GoalWorkingState.REACTIVATIONS, GoalWorkingState.SUITE_MOVED_REOPENS)) {
            if (getGoalMetadataInt(g, key) > 0) return false;
        }
        return getCriteriaPassStatus(g).isEmpty();
    }

    void saveStatusChanges(List<GoalEntity> changed) {
        for (GoalEntity goal : changed) goalGraphService.save(goal);
    }

    /**
     * Changes goal definitions as {@code changes} propose. A changed definition of a fulfilled goal reopens it and
     * its fulfilled ancestors in the journal, and the tree takes those statuses at once.
     *
     * @return the goals whose status changed
     */
    List<GoalEntity> admitRedefinitions(List<Redefinition> changes) {
        if (changes.isEmpty()) return List.of();
        submit(changes.stream().map(Redefinition::proposed).toList(),
                "the changed definition of " + changes.stream().map(change -> change.goal().getId()).toList());
        changes.forEach(Redefinition::apply);
        return applyCommittedStatuses();
    }

    /**
     * T3-AW: stores acceptance criteria in a goal's metadata and re-persists.
     * Called by PlanningCoordinator after injecting a subgoal when the LLM provided criteria.
     */
    public void setAcceptanceCriteria(String goalId, List<String> criteria) {
        setAcceptanceCriteria(goalId, criteria, null);
    }

    /**
     * As above, for a goal derived from {@code source} (divided, graduated, a residue): a criterion the source
     * declared keeps the source's binding stamp instead of being classified again (T4-MD D2) -- the stamps were
     * decided before any work, and a second classification after the source failed is how a stated requirement could
     * turn optional. A null source classifies every criterion.
     */
    void setAcceptanceCriteria(String goalId, List<String> criteria, GoalView source) {
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        if (criteria == null || criteria.isEmpty()) return;
        // Two classes of text are sentenced to never become criteria, both dropped here at the
        // single write choke point (a goal left criteria-less falls back to
        // description-as-requirement):
        // 1. the structural placeholder — a protocol sentinel, not a requirement;
        // 2. diagnostic INSTRUCTIONS ("Diverge — …", "[BUILD_FIX] …") — work orders about a past
        //    build state, unconfirmable once the defect is fixed. They leak in as criteria via
        //    description-copying paths (consolidation merges, unconfirmed-criteria attachment);
        //    run 9 (2026-07-04) ended with two stale divergence instructions as the artifact's
        //    only closure wall.
        // 3. T4-DJ: an invented FILE PATH inside an otherwise-fine criterion. The seed states
        //    behaviour, not layout, so "X.java exists at <path>" asserts something nothing stated
        //    and lets the loop contradict itself — a correct file rejected at 0.42 for sitting
        //    where the loop's own package constraint put it. The file requirement survives; the
        //    invented location does not.
        List<String> declared = criteria.stream()
                .filter(c -> c != null && !c.isBlank())
                .filter(c -> !RequirementPhrasingNormalizer.isStructuralCriterionPlaceholder(c))
                .filter(c -> !com.walpro.autobuilder.run.build.BlockerTypes.isDiagnosticInstruction(c))
                .map(RequirementPhrasingNormalizer::stripInventedFilePath)
                .toList();
        if (declared.size() < criteria.size()) {
            log.info("setAcceptanceCriteria: dropped {} placeholder/instruction criterion(s) for goal {}",
                    criteria.size() - declared.size(), goalId);
        }
        if (declared.isEmpty()) return;
        var change = GoalCommands.Redefinition.of(g).criteria(declared);
        var binding = carriedOrClassified(g, declared, source);
        if (binding != null) change = change.planning(planning -> planning.withCriteriaBinding(binding));
        redefine(List.of(change));
        persist();
        try {
            goalGraphService.save(g);
        } catch (HttpServerErrorException e) {
            log.debug("Neo4j criteria update failed for goal {} (ignoring): {}", goalId, e.getMessage());
        }
    }

    /**
     * The binding stamps of {@code declared}: a criterion {@code source} declares (same text) carries the source's
     * stamp, or none when the source had none (which reads as stated by the specification); the rest are classified.
     * Null when nothing is stamped.
     */
    Map<String, String> carriedOrClassified(GoalEntity g, List<String> declared, GoalView source) {
        List<String> sourceCriteria = source == null ? List.of()
                : source.getAcceptanceCriteria().stream().map(c -> c == null ? null : c.trim()).toList();
        Map<String, String> binding = new HashMap<>();
        List<Integer> unmatched = new ArrayList<>();
        for (int i = 0; i < declared.size(); i++) {
            int k = sourceCriteria.indexOf(declared.get(i).trim());
            if (k < 0) {
                unmatched.add(i);
                continue;
            }
            String stamp = source.getPlanning().criteriaBinding().get(String.valueOf(k + 1));
            if (stamp != null) binding.put(String.valueOf(i + 1), stamp);
        }
        if (!unmatched.isEmpty()) {
            var classified = criteriaBinding(g, unmatched.stream().map(declared::get).toList());
            if (classified != null) {
                for (int j = 0; j < unmatched.size(); j++) {
                    String stamp = classified.get(String.valueOf(j + 1));
                    if (stamp != null) binding.put(String.valueOf(unmatched.get(j) + 1), stamp);
                }
            }
        }
        return binding.isEmpty() && unmatched.size() == declared.size() ? null : binding;
    }

    /**
     * Spec-grounding stamp (run 19, 2026-07-07): classifies each declared criterion against the
     * root specification and records the per-criterion binding as goal metadata
     * ({@code criteriaBinding}: 1-based index → {@code "SPEC"} | {@code "AUTHORED"}). Runs at
     * the same choke point that already drops placeholders/instructions, so every write path
     * (planner, analysis, consolidation carry, division, closure-edge injection) is covered.
     *
     * <p>Two layers: (1) deterministic — criteria on BUILD_FIX-stamped goals are always
     * AUTHORED (build health is gate-owned; run 19's root-blocker "handled as strings where
     * required" was a compile-diagnostic snapshot fossilized as a requirement); (2) one cached LLM pass
     * for the rest. Abstain (no answer) stamps nothing — absent binding means SPEC, so the
     * gate never fails open into advisory when the model is down.
     */
    Map<String, String> criteriaBinding(GoalEntity g, List<String> declared) {
        if (goalPlannerConfig == null) return null;
        boolean gateOwned = com.walpro.autobuilder.run.build.BlockerTypes.isBuildFix(g)
                // The criteria gate's item carries seed requirements verbatim; stamping them
                // AUTHORED demoted the specification's own words to advisory.
                && !com.walpro.autobuilder.run.build.BlockerTypes.isFromCriteriaGate(g);
        Map<String, String> binding = new HashMap<>();
        if (gateOwned) {
            for (int i = 1; i <= declared.size(); i++) binding.put(String.valueOf(i), "AUTHORED");
        } else {
            if (criteriaGroundingService == null) return null;
            GoalEntity root = rootGoalEntity();
            if (root == null || specification() == null || specification().isBlank()) return null;
            Map<Integer, Boolean> grounded = criteriaGroundingService.classifyGrounded(
                    new com.walpro.autobuilder.port.CapabilityRunner.Scope(tree.cycleContext != null
                            ? tree.cycleContext.cycleName() : "goal-definition", List.of(g.getId(), root.getId())),
                    specification(), declared);
            if (grounded.isEmpty()) return null; // no answer — keep the SPEC default
            for (Map.Entry<Integer, Boolean> e : grounded.entrySet()) {
                binding.put(String.valueOf(e.getKey()), e.getValue() ? "SPEC" : "AUTHORED");
            }
        }
        long authored = binding.values().stream().filter("AUTHORED"::equals).count();
        if (authored > 0) {
            log.info("criteria-grounding: goal [{}] — {} of {} criterion(s) stamped AUTHORED (advisory; cannot block closure or burn budget)",
                    g.getId(), authored, declared.size());
        }
        return binding;
    }

    /**
     * Rewords a goal (the operator's edit in the goal explorer); the journal admits the new wording at once.
     *
     * @return false when there is no such goal
     */
    public synchronized boolean updateDescription(String goalId, String description) {
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return false;
        redefine(List.of(GoalCommands.Redefinition.of(g).wording(description)));
        persist();
        saveGoalMetadata(g);
        return true;
    }

    /** Changes a goal's planning as {@code change} makes it; the journal admits the change first. */
    public void updatePlanning(String goalId, java.util.function.UnaryOperator<GoalPlanning> change) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null) return;
        redefine(List.of(GoalCommands.Redefinition.of(goal).planning(change)));
        saveGoalMetadata(goal);
    }

    /** Changes the work item a goal records -- the check that raised it, its claim, its blocker type. */
    public void updateWorkItem(String goalId, java.util.function.UnaryOperator<GoalPlanning.WorkItem> change) {
        updatePlanning(goalId, planning -> planning.withWorkItem(change.apply(planning.workItemOrEmpty())));
    }

    /**
     * T2-DC: persist the set of Java identifiers cited in this goal's description or criteria
     * that could not be grounded against the on-disk output tree. Stored as a comma-joined
     * list in the goal's planning so future heuristics (e.g. T2-DD's
     * rollback streak escalation) can query repeated hallucinations cross-cycle without
     * re-deriving from the description.
     */
    public void setUndefinedSymbols(String goalId, java.util.Collection<String> symbols) {
        if (symbols == null || symbols.isEmpty()) return;
        updatePlanning(goalId, planning -> planning.withUndefinedSymbols(List.copyOf(symbols)));
    }

    /**
     * T3-BZ: re-points every banked criterion and goal description at a file the loop has just
     * relocated, so a repair cannot leave the goal tree asserting something it made false.
     *
     * <p>Walks every goal, not only the active one: a criterion banked on a COMPLETED goal is
     * still read at the closure edge, and a description on a queued goal still steers the
     * planner. Returns the number of goals changed, for the caller's log.
     */
    public int rewriteRelocatedFileReferences(String oldPath, String newPath) {
        if (oldPath == null || newPath == null || oldPath.equals(newPath)) return 0;
        List<GoalCommands.Redefinition> changes = new ArrayList<>();
        for (GoalEntity g : tree.goals.values()) {
            if (g == null) continue;
            String newDescription = null;
            List<String> newCriteria = null;

            String description = g.getDescription();
            if (description != null) {
                String rewritten = RequirementPhrasingNormalizer
                        .rewriteRelocatedReferences(description, oldPath, newPath);
                if (!rewritten.equals(description)) newDescription = rewritten;
            }

            List<String> list = g.getAcceptanceCriteria();
            if (!list.isEmpty()) {
                List<String> rewritten = new ArrayList<>(list.size());
                boolean criteriaChanged = false;
                for (Object o : list) {
                    String c = o == null ? null : o.toString();
                    String r = RequirementPhrasingNormalizer.rewriteRelocatedReferences(c, oldPath, newPath);
                    rewritten.add(r);
                    if (r != null && !r.equals(c)) criteriaChanged = true;
                }
                if (criteriaChanged) newCriteria = rewritten;
            }

            if (newDescription != null || newCriteria != null) {
                changes.add(GoalCommands.Redefinition.of(g).wording(newDescription).criteria(newCriteria));
            }
        }
        int changed = changes.size();
        redefine(changes);
        for (var change : changes) {
            try {
                goalGraphService.save(change.goal());
            } catch (Exception e) {
                log.debug("T3-BZ: graph update failed for goal {} (ignoring): {}", change.goal().getId(), e.toString());
            }
        }
        if (changed > 0) {
            persist();
            log.info("T3-BZ: {} relocated to {} — re-pointed {} goal(s) whose criteria or description "
                    + "named the vacated path.", oldPath, newPath, changed);
        }
        return changed;
    }

    // ---- changing a status, through the journal ----

    /** Submits a disposition to the journal and mirrors the committed status onto the goal. */
    void recordGoalDisposition(GoalEntity goal, GoalDisposition kind, List<String> followUp, String rationale) {
        dispose(goal, kind, followUp, rationale);
    }

    /** Submits a disposition with the current plan, and puts the status the journal committed onto the goal. */
    void dispose(GoalEntity goal, GoalDisposition kind, List<String> followUp, String rationale) {
        try {
            journal.define(tree.goals.values());
            journal.dispose(goal.getId(), kind, followUp, rationale);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        applyCommittedStatus(goal);
    }

    /** Sets the goal's status, timestamps and resolution from the journal, as recovery does after a restart. */
    void applyCommittedStatus(GoalEntity goal) {
        try {
            var published = journal.committedGoal(goal.getId(), tree.goals.values())
                    .orElseThrow(() -> new IllegalStateException("Goal " + goal.getId() + " is missing from the journal"));
            GoalEntityMapping.applyCommittedStatus(goal, published);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<GoalEntity> applyCommittedStatuses() {
        var changed = new ArrayList<GoalEntity>();
        try {
            for (var published : journal.committedGoals(tree.goals.values())) {
                GoalEntity goal = tree.goals.get(published.source());
                if (goal != null && GoalEntityMapping.applyCommittedStatus(goal, published)) changed.add(goal);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return changed;
    }

    /**
     * Sets status SUBSUMED directly (skipping the GIVEN_UP transition + cascade in
     * {@link #markGoalGivenUp}) so the T2-DR closure rule and abandoned-goal query treat the
     * goal as intentionally retired rather than failed work. Advances {@code currentSubGoalId}
     * when the retired goal was current. Persists to Neo4j and JSON.
     */
    GoalProgressApplicationResult transitionToSubsumed(GoalEntity g, String resolution,
                                                                SubsumptionReason subsumptionReason) {
        return transitionToSubsumed(g, resolution, subsumptionReason, GoalDisposition.SUBSUMED, List.of());
    }

    GoalProgressApplicationResult transitionToSubsumed(GoalEntity g, String resolution,
                                                                SubsumptionReason subsumptionReason,
                                                                GoalDisposition kind, List<String> followUp) {
        String goalId = g.getId();
        String beforeCurrentSubGoalId = current.id();
        GoalStatus rootBefore = (tree.rootId != null && tree.goals.get(tree.rootId) != null)
                ? tree.goals.get(tree.rootId).getStatus()
                : null;

        recordGoalDisposition(g, kind, followUp, resolution);
        if (subsumptionReason != null) {
            redefine(List.of(GoalCommands.Redefinition.of(g)
                    .planning(planning -> planning.withSubsumptionReason(subsumptionReason.name()))));
        }
        persist();
        goalGraphService.save(g);
        log.info("transitionGoal: goalId={} -> SUBSUMED (reason={}, resolution='{}')",
                goalId, subsumptionReason, resolution);

        if (goalId.equals(current.id())) {
            String next = current.moveOnFrom(goalId, selection());
            if (next != null) ensureAttemptIdsFor(next);
            persistPointersToGraph();
        }

        GoalStatus rootAfter = (tree.rootId != null && tree.goals.get(tree.rootId) != null)
                ? tree.goals.get(tree.rootId).getStatus()
                : null;
        boolean rootAutoCompleted = (rootBefore == GoalStatus.ACTIVE && rootAfter == GoalStatus.COMPLETED);
        boolean advanced = kind == GoalDisposition.GRADUATED && !Objects.equals(beforeCurrentSubGoalId, current.id());
        return new GoalProgressApplicationResult(goalId, advanced,
                beforeCurrentSubGoalId, current.id(), rootAutoCompleted);
    }

    /**
     * Reverses a terminal ({@code COMPLETED} or {@code GIVEN_UP}) goal back to {@code ACTIVE}.
     * Clears the completed/givenUp timestamps and the resolution so downstream logic no longer
     * treats the goal as terminal. Cascades up to any terminal ancestors (including the root)
     * so the reactivated node is actually reachable by the loop — a subgoal under a GIVEN_UP
     * parent would otherwise still be effectively dead.
     *
     * <p>No-op when the goal is already ACTIVE. Returns the ordered list of goal ids that were
     * flipped (target first, then ancestors in parent-walk order) — useful for the UI and for
     * tests. Writes each affected goal to Neo4j and re-persists the JSON snapshot.
     */
    public List<String> reactivateGoal(String id) {
        GoalEntity g = tree.goals.get(id);
        if (g == null) {
            log.warn("reactivateGoal: unknown goalId={}", id);
            return List.of();
        }

        List<String> flipped = GoalRetirement.reopenedByReactivating(id, tree.goals);
        for (String reopenedId : flipped) {
            GoalEntity cursor = tree.goals.get(reopenedId);
            recordGoalDisposition(cursor, GoalDisposition.REOPENED, List.of(), "Goal reactivated");
            clearCriteriaBankAfterRefutation(cursor.getId());
            try {
                goalGraphService.save(cursor);
            } catch (HttpServerErrorException e) {
                log.debug("Neo4j reactivate save failed for {} (ignoring): {}", cursor.getId(), e.getMessage());
            }
        }

        if (!flipped.isEmpty()) {
            persist();
            log.info("reactivateGoal: flipped {} goal(s) back to ACTIVE (target={}, cascade={})",
                    flipped.size(), id, flipped);
        } else {
            log.info("reactivateGoal: goalId={} already ACTIVE — nothing to flip", id);
        }
        return flipped;
    }

    void markGoalStatus(String id, Function<GoalEntity, Void> action) {
        GoalEntity g = tree.goals.get(id);
        if (g != null) {
            action.apply(g);
            persist();
        }
    }

    /**
     * Closes a goal in the journal on the current plan, with the caller's evidence: the definitions are published
     * first, then the journal judges. {@code observedOn} (may be null) names the inputs an earlier observation was made
     * on.
     *
     * @return why the goal was not closed, or empty when it is fulfilled
     */
    Optional<String> close(GoalEntity goal, String resolution, String basis, Map<String, String> observedOn,
                           java.util.function.BiPredicate<List<String>, Map<String, String>> check) {
        try {
            publishGoalDefinitions();
            return journal.close(goal.getId(), resolution, basis, observedOn, check);
        } catch (IOException | RuntimeException e) {
            return Optional.of(e.toString());
        }
    }

    /**
     * Publishes the planner's goal definitions to the journal, so the kernel decides on the current plan.
     * A changed definition of a fulfilled goal reopens it there; {@link GoalTreeSync#recoverJournalGoals()} brings that back.
     */
    public synchronized void publishGoalDefinitions() throws IOException {
        journal.define(tree.goals.values());
    }

    boolean publishedOn(Map<String, String> inputs) {
        try {
            return journal.arePublishedInputs(inputs);
        } catch (IOException | RuntimeException e) {
            log.debug("T4-MG: published inputs unreadable: {}", e.toString());
            return false;
        }
    }

    void submit(List<? extends GoalView> goals, String what) {
        try {
            journal.define(goals);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("The journal refused " + what, e);
        }
    }

    // ---- working state and criteria evidence (not journaled) ----

    /** Sets a goal's working state; a null value removes the entry. Not part of the definition: no journal. */
    void putWorkingState(GoalEntity goal, Map<String, ?> entries) {
        putAll(goal.getMetadata(), entries);
    }

    static void putAll(Map<String, Object> metadata, Map<String, ?> entries) {
        entries.forEach((key, value) -> {
            if (value == null) metadata.remove(key);
            else metadata.put(key, value);
        });
    }

    /**
     * Persists a goal's working state to the views. A definition key never reaches a goal here: it goes through
     * {@link GoalCommands}, which the journal admits first (T4-MD step 2).
     */
    void saveGoalMetadata(GoalEntity goal) {
        if (goal == null) return;
        goalGraphService.save(goal);
        publishTreePersisted();   // T5-BO: criteria met, merge count, description -- the view shows them all
    }

    /** Stores working-state entries on a goal and persists them in one save; a definition key is refused. */
    public void putGoalMetadata(String goalId, Map<String, ?> entries) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null || entries.isEmpty()) return;
        putWorkingState(goal, entries);
        saveGoalMetadata(goal);
    }

    /** T4-CC: stores a string flag in goal metadata and persists the change. */
    public void setGoalMetadataString(String goalId, String key, String value) {
        var entry = new HashMap<String, Object>();
        entry.put(key, value);
        putGoalMetadata(goalId, entry);
    }

    public AttemptIds ensureAttemptIdsFor(String goalId) {
        if (goalId == null || goalId.isBlank()) {
            return new AttemptIds(null, null);
        }

        GoalEntity g = tree.goals.get(goalId);
        if (g == null) {
            return new AttemptIds(null, null);
        }

        // A goal holds its own mutable working-state map whatever it was loaded from (GoalEntity.setMetadata); an
        // immutable map once failed the application's boot here (2026-07-26).
        Map<String, Object> meta = g.getMetadata();

        boolean changed = false;

        String attemptId = asString(meta.get(META_ATTEMPT_ID));
        if (attemptId == null || attemptId.isBlank()) {
            attemptId = "attempt-" + UUID.randomUUID();
            meta.put(META_ATTEMPT_ID, attemptId);
            changed = true;
        }

        String parentAttemptId = asString(meta.get(META_PARENT_ATTEMPT_ID));
        String parentGoalId = g.getParentId();

        if (parentGoalId == null || parentGoalId.isBlank()) {
            // root scope
            parentAttemptId = null;
            if (meta.containsKey(META_PARENT_ATTEMPT_ID)) {
                meta.remove(META_PARENT_ATTEMPT_ID);
                changed = true;
            }
        } else {
            AttemptIds parent = ensureAttemptIdsFor(parentGoalId);
            String expectedParentAttemptId = parent.attemptId();

            if (expectedParentAttemptId != null && !expectedParentAttemptId.isBlank()) {
                if (parentAttemptId == null || parentAttemptId.isBlank()
                        || !expectedParentAttemptId.equals(parentAttemptId)) {
                    parentAttemptId = expectedParentAttemptId;
                    meta.put(META_PARENT_ATTEMPT_ID, parentAttemptId);
                    changed = true;
                }
            }
        }

        if (changed) {
            persist();
            try {
                goalGraphService.save(g);
            } catch (Exception ignored) {
            }
        }

        return new AttemptIds(attemptId, parentAttemptId);
    }

    /** T1-BG/T3-BI: records the goal's criteria bank and saves the goal. */
    public void saveCriteriaPassStatus(String goalId, Map<Integer, Boolean> status) {
        GoalEntity goal = goalEntity(goalId);
        if (goal == null) return;
        CriteriaLedger.record(goal, status);
        saveGoalMetadata(goal);
    }

    void bankAllCriteriaTrueIfDefined(String goalId) {
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        int count = declaredCriteria(g).size();
        if (count > 0) saveCriteriaPassStatus(goalId, CriteriaLedger.allMet(count));
    }

    /**
     * T2-FB: drops a subgoal's banked criteria after its closure claim was refuted, so
     * {@link #allCriteriaDefinedAndBanked} reads false and T3-BL's early exit yields instead of
     * re-making the refuted claim. Returns true when a bank was actually present and removed —
     * the caller logs on that, so a run shows the livelock being broken rather than a line that
     * fires whether or not it did anything.
     */
    boolean clearCriteriaBankAfterRefutation(String goalId) {
        return clearCriteriaBankAfterRefutation(goalId, List.of());
    }

    /**
     * T4-CU: as above, dropping only the banked reads for {@code refutedCriteria} when the
     * verifier could say which criteria were refuted.
     *
     * <p>Dropping the WHOLE map was deliberate and is still the fallback, but the reason it was
     * deliberate has gone: the refutation used to arrive as prose that did not name a criterion,
     * so matching it back to one would have been code consuming prose for control flow. The port
     * now returns the criteria themselves, so the narrow drop is available without that coupling.
     * Re-verifying a criterion that did hold costs a re-check; trusting one inside a refuted claim
     * is how false completions happen — so an UNATTRIBUTED refutation still clears everything.
     */
    boolean clearCriteriaBankAfterRefutation(String goalId, List<String> refutedCriteria) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null || goal.getMetadata() == null) return false;
        Map<Integer, Boolean> m = CriteriaLedger.results(goal);
        if (m.isEmpty()) return false;
        var narrowed = CriteriaLedger.afterRefutation(declaredCriteria(goal), refutedCriteria, getCriteriaPassStatus(goal))
                .orElse(null);
        if (narrowed != null) {
            saveCriteriaPassStatus(goalId, narrowed);
            log.info("T2-FB: cleared {} of {} banked criterion read(s) for {} — the refutation named"
                            + " which criteria it contradicted, so the rest stand",
                    m.size() - narrowed.size(), m.size(), goalId);
            return true;
        }
        CriteriaLedger.forget(goal);
        saveGoalMetadata(goal);
        log.info("T2-FB: cleared {} banked criterion read(s) for {} — the claim they supported was"
                + " refuted, so they must be re-earned before it can be made again", m.size(), goalId);
        return true;
    }

    /** The declared criteria at their bank positions; a null entry stays, so later positions do not shift. */
    static List<String> declaredCriteria(GoalEntity goal) {
        Object raw = goal.getAcceptanceCriteria();
        if (!(raw instanceof List<?> declared)) return List.of();
        List<String> out = new ArrayList<>(declared.size());
        for (Object criterion : declared) out.add(criterion == null ? null : criterion.toString());
        return out;
    }

    // ---- saving the tree ----

    void persist() {
        emitStatusTransitions();
        try {
            tree.write();
        } catch (IOException e) {
            log.error("Failed to persist goal stack", e);
        }
        publishTreePersisted();
    }

    void persistPointersToGraph() {
        if (tree.rootId == null || tree.rootId.isBlank()) return;
        // currentSubGoalId may be null when exhausted; that's still valuable state.
        goalGraphService.setState(tree.rootId, current.id());
    }

    /** T5-BO: best-effort -- a view that cannot be told must never fail the write it would be told about. */
    void publishTreePersisted() {
        if (applicationEventPublisher == null) return;
        try {
            applicationEventPublisher.publishEvent(new GoalTreePersistedEvent(tree.cycleContext));
        } catch (RuntimeException e) {
            log.debug("T5-BO: goal tree change not relayed to the live view: {}", e.getMessage());
        }
    }

    /**
     * T5-I: goal_status_changed has ONE home — the persist() durability chokepoint. Every status
     * write (transitionGoal, cascade setStatus, entity markCompleted/markGivenUp, T2-DR
     * promotion, reactivation) becomes durable through persist(), so diffing a shadow map here
     * observes them all without instrumenting each mutation site. First sighting of an id seeds
     * silently: goal creation is planning_run's story, and startup load/sync must not replay a
     * prior run's history as fresh transitions. Seeding happens even while the logger is unwired
     * so a late-autowired logger cannot replay the backlog either.
     */
    void emitStatusTransitions() {
        String cycleId = tree.cycleContext != null ? tree.cycleContext.cycleName() : null;
        for (GoalEntity g : tree.goals.values()) {
            GoalStatus prev = lastObservedStatus.put(g.getId(), g.getStatus());
            if (behaviourLogger != null && prev != null && prev != g.getStatus()) {
                behaviourLogger.goalStatusChanged(cycleId, g.getId(),
                        prev.name(), g.getStatus().name(), g.getResolution());
            }
            appendGoalTransition(cycleId, g, prev);
        }
        lastObservedStatus.keySet().retainAll(tree.goals.keySet());
        // T4-EC: a run made from a merge session reports its goal tree into it, as it happens.
        if (mergeSessionMirror != null) mergeSessionMirror.observe(List.copyOf(tree.goals.values()), tree.rootId);
    }

    /**
     * T4-DQ blocker 1: the same chokepoint now also APPENDS the change to the goal-transition log,
     * which is what makes goal state rewindable — it used to be overwritten in place, and an
     * overwritten value has nothing to return to. The behaviour event above answers "what changed
     * during this run" and seeds a first sighting silently; the log's own seeding rule is
     * {@link GoalTransitionLog#observe}. A rewind writes its own events, so nothing is observed while it runs.
     */
    void appendGoalTransition(String cycleId, GoalEntity g, GoalStatus prev) {
        if (goalTransitionLog != null && !rewindInProgress) goalTransitionLog.observe(g, prev, cycleId);
    }

    // ---- reads the writes need ----

    /** What the project is for, as the inputs say it; null while there is no root. */
    String specification() {
        return purpose.specification(rootGoalEntity());
    }

    private GoalEntity rootGoalEntity() {
        return tree.goals.get(tree.rootId);
    }

    private GoalEntity goalEntity(String id) {
        return id != null ? tree.goals.get(id) : null;
    }

    private NextGoalSelection selection() {
        return tree.order();
    }

    private List<GoalView> getSubGoals(String parentId) {
        return List.copyOf(selection().children(parentId));
    }

    private static int getGoalMetadataInt(GoalView goal, String key) {
        return GoalWorkingState.count(goal, key);
    }

    private static Map<Integer, Boolean> getCriteriaPassStatus(GoalView goal) {
        return CriteriaLedger.results(goal);
    }

    private static String asString(Object o) {
        return (o == null) ? null : String.valueOf(o);
    }

    // ---- The current subgoal set by name, and the planned-once mark ----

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
        ensureAttemptIdsFor(subGoalId);

        // graph-primary pointer update
        persistPointersToGraph();

        // JSON snapshot (derived)
        persist();

        log.info("Activated subgoal: {} (reason={})", subGoalId, reason);
        return true;
    }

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
        ensureAttemptIdsFor(goalId);
        persistPointersToGraph();

        persist();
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
            persist();
        }
    }

    // ---- Planning: reproposal counts, the planning wave, the plan's rationale, first-wave work ----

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
        saveGoalMetadata(g);
        return next;
    }

    /** T1-EI: clear reproposal count after a reactivation (or other reset path). */
    public void clearReproposals(String goalId) {
        if (goalId == null) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        g.getMetadata().remove(GoalWorkingState.REPROPOSALS);
        g.getMetadata().remove(GoalWorkingState.LAST_REPROPOSED_CYCLE);
        saveGoalMetadata(g);
    }

    /**
     * T1-DG: Advances {@code tree.planningRunId} by 1 and persists the new value on the root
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

    /**
     * T3-BH: stores the plan rationale in the parent goal's metadata and re-persists.
     * Called by PlanningCoordinator after injecting a batch of subgoals when PlanRationale: was emitted.
     */
    public void setPlanRationale(String goalId, String rationale) {
        if (rationale == null || rationale.isBlank()) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        redefine(List.of(GoalCommands.Redefinition.of(g).planning(planning -> planning.withRationale(rationale))));
        persist();
        try {
            goalGraphService.save(g);
        } catch (HttpServerErrorException e) {
            log.debug("Neo4j plan-rationale update failed for goal {} (ignoring): {}", goalId, e.getMessage());
        }
    }

    /** Adds the gaps under the root with planningRunId 0, so they become the new first-wave minimum. */
    List<String> createFirstWaveWork(List<String> descriptions) {
        int savedRunId = tree.planningRunId;
        tree.planningRunId = 0;
        try {
            return addSubGoalsBatch(descriptions, tree.rootId, true, "coverage-retro", null);
        } finally {
            tree.planningRunId = savedRunId;
        }
    }

    // ---- Inputs landing in the tree: a further input, an import's intent, decided work, a withdrawal ----

    /**
     * T4-EC slice 3: a further text input, its obligations generated like the seed's and editable like them. A
     * project input brings the obligations it verified instead (slice 4).
     */
    public com.walpro.autobuilder.run.goal.InputEntry addInput(String content, String addedBy) {
        purpose.specification();
        var input = purpose.addInput(com.walpro.autobuilder.run.goal.InputEntry.KIND_TEXT, content, addedBy);
        if (seedObligationsGenerator != null) seedObligationsGenerator.ensureFor(content, purpose.obligationsPath(input));
        if (derivedTests != null) derivedTests.ensureFor(purpose.specification());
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
        GoalEntity working = current.id() != null ? tree.goals.get(current.id()) : null;
        GoalEntity root = tree.goals.get(tree.rootId);
        if (root.getStatus() == GoalStatus.COMPLETED || root.getStatus() == GoalStatus.GIVEN_UP) {
            recordGoalDisposition(root, GoalDisposition.REOPENED, List.of(), "New project input");
            goalGraphService.save(root);
            log.info("T4-EC: root goal reset to ACTIVE: an input arrived");
        }
        tree.unanswerableAtClosure = null;
        String id = "goal-" + java.util.UUID.randomUUID();
        // Work under way finishes first: a half-made change is not landed over, and the planner reaches this goal next.
        addSubGoal(id, intent, working == null || working.getStatus() != GoalStatus.ACTIVE, tree.rootId, "planner", null);
        updatePlanning(id, planning -> planning.withInputId(inputId));
        if (!criteria.isEmpty()) setAcceptanceCriteria(id, criteria);
        persist();
        return id;
    }

    /** T4-EG: {@code criteria} added to a goal a kept import's goal was unified with, each banked as met. */
    public void addMetCriteria(String goalId, List<String> criteria) {
        GoalEntity g = tree.goals.get(goalId);
        if (g == null || criteria.isEmpty()) return;
        List<String> all = new ArrayList<>(GoalTree.acceptanceCriteriaOf(g));
        List<String> added = criteria.stream().filter(c -> !all.contains(c)).distinct().toList();
        if (added.isEmpty()) return;
        all.addAll(added);
        Map<Integer, Boolean> bank = CriteriaLedger.results(g);
        setAcceptanceCriteria(goalId, all);
        // Banked by where each one actually stands: the write may drop a line it will not keep as a criterion.
        saveCriteriaPassStatus(goalId, CriteriaLedger.withMet(GoalTree.acceptanceCriteriaOf(g), added, bank));
        persist();
    }

    /**
     * What the gate refused is not banked any more. Left true, the early exit took the item as finished every cycle and
     * skipped the agents, the gate refused it every cycle, and nothing could change: 0.4 s cycles on one item until the
     * convergence brake halted the run, with the work undone (field121; three runs of 2026-10-26 before it).
     */
    void unbank(GoalEntity g, List<String> criteria, List<String> refused) {
        saveCriteriaPassStatus(g.getId(), CriteriaLedger.withRefused(criteria, refused, CriteriaLedger.results(g)));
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
            carried.addAll(GoalTree.acceptanceCriteriaOf(g));
            if (g.getStatus() == GoalStatus.ACTIVE || g.getStatus() == GoalStatus.COMPLETED) {
                recordGoalDisposition(g, GoalDisposition.SUBSUMED, List.of(), "its import was cancelled");
                goalGraphService.save(g);
            }
        }
        if (current.isStale(tree.order()) && tree.goals.get(current.id()) != null) current.point(null);
        persist();
        return carried;
    }

    /** T4-EC slice 5: a decided rule as work: under the root, carrying the rule as its criterion; a finished root reopened. */
    public String addDecidedWork(String description, String inputId) {
        return addDecidedWork(description, inputId, null);
    }


    /** T1-GX: as above, the work item carrying the id of the conflict whose decision made it. */
    public String addDecidedWork(String description, String inputId, String conflictId) {
        GoalEntity root = tree.goals.get(tree.rootId);
        if (root.getStatus() == GoalStatus.COMPLETED || root.getStatus() == GoalStatus.GIVEN_UP) {
            recordGoalDisposition(root, GoalDisposition.REOPENED, List.of(), "New decided work");
            goalGraphService.save(root);
        }
        tree.unanswerableAtClosure = null;
        String id = "goal-" + java.util.UUID.randomUUID();
        addSubGoal(id, description, current.id() == null, tree.rootId, "planner", null);
        updatePlanning(id, planning -> planning.withInputId(inputId));
        if (conflictId != null && !conflictId.isBlank()) setGoalMetadataString(id, GoalWorkingState.CONFLICT_ID, conflictId);
        setAcceptanceCriteria(id, List.of(description));
        persist();
        return id;
    }

    // ---- Working state and criteria evidence, written ----

    /** Increments an integer counter in the goal's working state and saves it. */
    public void incrementGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return;
        GoalWorkingState.increment(goal, key);
        saveGoalMetadata(goal);
    }

    /** T2-EI slice 1b: resets an integer counter in the goal's working state to 0 (e.g. on a granted retry). */
    public void resetGoalMetadataInt(String goalId, String key) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return;
        GoalWorkingState.reset(goal, key);
        saveGoalMetadata(goal);
    }

    /**
     * T4-DW: stores the criteria a boot-gate work item was raised from, so the retirement can require those same
     * criteria to be re-probed and pass rather than accepting the absence of a contradiction.
     */
    public void setGoalMetadataStrings(String goalId, String key, List<String> values) {
        if (values == null || values.isEmpty()) return;
        putGoalMetadata(goalId, Map.of(key, List.copyOf(values)));
    }

    /** Increments the merge count for a goal (the merge agent, after a successful merge). */
    public void incrementGoalMergeCount(String goalId) {
        incrementGoalMetadataInt(goalId, GoalWorkingState.MERGES);
    }

    /**
     * Records the files merged for a goal, so the abandoned-goals backtrace can name them as potentially usable.
     * Duplicates are ignored; only the file name is kept, for readability in prompts.
     */
    @SuppressWarnings("unchecked")
    public void recordMergedFiles(String goalId, java.util.Collection<String> paths) {
        if (goalId == null || paths == null || paths.isEmpty()) return;
        GoalEntity g = tree.goals.get(goalId);
        if (g == null) return;
        List<String> stored = (List<String>) g.getMetadata().computeIfAbsent(GoalWorkingState.MERGED_FILES, k -> new ArrayList<>());
        for (String p : paths) {
            if (p == null) continue;
            String name = p.contains("/") ? p.substring(p.lastIndexOf('/') + 1) : p;
            if (!stored.contains(name)) stored.add(name);
        }
        saveGoalMetadata(g);
    }

    /** T3-BK: records the goal's fail streaks and saves the goal. */
    public void saveCriteriaFailStreak(String goalId, Map<Integer, Integer> streak) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return;
        CriteriaLedger.recordFailStreaks(goal, streak);
        saveGoalMetadata(goal);
    }

    /**
     * T4-BZ-3 (I6): persists the subgoal-scoped OPEN REQUESTS to the goal's working state (read back by
     * {@link GoalWorkingState#subgoalRequests}). The caller pre-filters to scoped kinds; an empty list clears the slot
     * so a consumed request does not resurrect on restore.
     */
    public void saveSubgoalRequests(String goalId, List<com.walpro.autobuilder.run.ChannelRequest> requests) {
        GoalEntity goal = goalId != null ? tree.goals.get(goalId) : null;
        if (goal == null) return;
        if (requests == null || requests.isEmpty()) {
            if (goal.getMetadata().remove(GoalWorkingState.SUBGOAL_REQUESTS) != null) saveGoalMetadata(goal);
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
        saveGoalMetadata(goal);
    }

    // ---- The pointer kept valid, and the tree pruned ----

    /** The attempt ids of the current scope: the current subgoal, else the root. */
    public AttemptIds ensureAttemptIdsForCurrentScope() {
        String scope = (current.id() != null && !current.id().isBlank()) ? current.id() : tree.rootId;
        return ensureAttemptIdsFor(scope);
    }

    /**
     * T1-EL: when the current-subgoal pointer names a goal that is not ACTIVE (or not in the tree), moves it to the next
     * ACTIVE leaf under the root and saves; what it did, or null when the pointer was healthy or there is no root.
     */
    public SubGoalRepair repairCurrentSubGoalIfStale() {
        GoalSelection.Move move = current.repairIfStale(tree.order());
        if (move == null) return null;
        if (move.to() != null) ensureAttemptIdsFor(move.to());
        persist();
        log.warn("T1-EL: current_subgoal_repaired oldId={} reason={} -> newId={}", move.from(), move.reason(), move.to());
        return new SubGoalRepair(move.from(), move.to(), move.reason());
    }

    public record SubGoalRepair(String oldId, String newId, String reason) {}

    /** Drops every goal that is not ACTIVE and has no ACTIVE child, and saves. */
    public void pruneCompletedBranches() {
        log.info("Pruning completed branches...");
        Set<String> toPrune = new HashSet<>();
        for (GoalEntity g : tree.goals.values()) {
            if (g.getStatus() != GoalStatus.ACTIVE
                    && tree.subGoalEntities(g.getId()).stream().noneMatch(child -> child.getStatus() == GoalStatus.ACTIVE)) {
                toPrune.add(g.getId());
            }
        }
        for (String id : toPrune) {
            GoalEntity g = tree.goals.get(id);
            if (g != null && g.getParentId() != null) {
                GoalEntity parent = tree.goals.get(g.getParentId());
                if (parent != null) parent.getSubGoals().removeIf(sg -> sg.getId().equals(id));
            }
            tree.goals.remove(id);
        }
        log.info("Pruned {} completed branches.", toPrune.size());
        persist();
    }
}
