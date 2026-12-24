package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalView;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.*;

/**
 * T4-MD step 8: what the project requires, as the closure and the observation read it -- the specification's stated
 * behaviours, the criteria bound to it, the question set a behavioural observation asks, what the inputs in force say
 * to use, and the output tree as it is on disk. It holds the inputs check's verdict cache and reads the project's
 * files; it changes no goal. The analysis checks read the goal tree through it ({@link com.walpro.autobuilder.analysis.GoalReadings}).
 */
@Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "verdicts on whether a removed type's work is still done, cached by question; asked again after a restart")
public class RequirementsView implements com.walpro.autobuilder.analysis.GoalReadings {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RequirementsView.class);

    private final GoalTree tree;
    private final com.walpro.autobuilder.goal.purpose.PurposeService purpose;
    private final FileService fileService;

    public RequirementsView(GoalTree tree, com.walpro.autobuilder.goal.purpose.PurposeService purpose,
                            FileService fileService) {
        this.tree = tree;
        this.purpose = purpose;
        this.fileService = fileService;
    }

    /** T2-EV: the specification's stated per-endpoint response behaviours; optional. */
    @Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.structure.SpecEndpointBehaviourQuery specBehaviourQuery;

    /** T4-DT: whether a criterion is exercisable against the running artifact; optional. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.build.ExercisableCriterionQuery exercisableCriterionQuery;

    /** T2-EI (D2): the deterministic endpoint-surface query; optional. */
    @Setter
    @Autowired(required = false)
    com.walpro.autobuilder.structure.EndpointSurfaceQuery endpointSurfaceQuery;

    @Override
    public List<String> writtenRequirementLines() {
        return purpose.requirements().writtenLines();
    }

    @Override
    public com.walpro.autobuilder.run.goal.InputEvent decidedInput(String goalId) {
        String eventId = tree.getGoalMetadataString(goalId, GoalWorkingState.CONFLICT_ID);
        if (eventId == null || eventId.isBlank()) return null;
        return purpose.event(eventId);
    }

    @Override
    public List<GoalView> getRemainingGoals() {
        return tree.getRemainingGoals();
    }

    @Override
    public List<GoalView> getCompletedGoals() {
        return tree.getCompletedGoals();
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
        GoalEntity goal = goalId != null ? tree.goalEntity(goalId) : null;
        if (goal == null) return false;
        var demanded = endpointSurfaceQuery.endpointFromWorkItem(goal.getDescription());
        if (demanded.isEmpty()) return false;
        Map<String, String> output = tree.cycleContext != null ? tree.cycleContext.previousOutput() : null;
        Optional<Boolean> built = endpointSurfaceQuery.isBuilt(demanded.get(), output);
        return built.isPresent() && !built.get();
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

        GoalEntity root = tree.rootGoalEntity();
        String specText = purpose.specification();

        List<String> candidates = new ArrayList<>(specDerived);
        for (GoalEntity leaf : tree.remainingGoalEntities()) {
            if (tree.getSubGoals(leaf.getId()).stream().anyMatch(c -> c.getStatus() == GoalStatus.ACTIVE)) continue;
            candidates.addAll(GoalTree.criteriaTextOf(leaf));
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
            var seed = purpose.ledger().seed();
            return seed != null && com.walpro.autobuilder.run.goal.InputEntry.BY_REVERSE_ENGINEERING.equals(seed.addedBy());
        } catch (RuntimeException e) {
            return false;
        }
    }

    public List<String> specDerivedRequirements() {
        List<String> out = new ArrayList<>();
        String spec = purpose.specification();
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
        String spec = purpose.specification();
        if (specBehaviourQuery != null && spec != null && !seedIsEarned()) {
            var stated = specBehaviourQuery.statedBehaviours(spec);
            for (var entry : stated.entrySet()) {
                out.addAll(specBehaviourQuery.criteriaFor(entry.getKey(), entry.getValue()));
            }
        }
        for (GoalEntity g : tree.allGoalEntities()) {
            Object raw = g.getAcceptanceCriteria();
            if (!(raw instanceof List<?> l)) continue;
            for (int i = 0; i < l.size(); i++) {
                Object c = l.get(i);
                if (c != null && !CriteriaBinding.isAuthored(g, i + 1)) out.add(c.toString());
            }
        }
        return out;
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

    /** T4-EC: what the inputs in force say to use and the tree does not, each as a line for the work item that fixes it. */
    List<com.walpro.autobuilder.goal.IntentCheck.Missing> inputTypesUnused() {
        Map<String, String> tree = outputNow();
        if (tree == null) return List.of();
        Set<String> startClasses = com.walpro.autobuilder.build.RunnableJarGuarantee.startClasses(tree);
        List<com.walpro.autobuilder.goal.IntentCheck.Missing> out = new ArrayList<>();
        for (var input : purpose.ledger().kept()) {
            String dir = "meta/inputs/" + input.id();
            try {
                if (!fileService.exists(dir + com.walpro.autobuilder.goal.IntentUse.USES_FILE)) continue;
                List<String> named = fileService.readFile(dir + com.walpro.autobuilder.goal.IntentUse.USES_FILE).lines().filter(l -> !l.isBlank()).toList();
                Set<String> placed = fileService.readFile(dir + "/placed.txt").lines().collect(java.util.stream.Collectors.toSet());
                out.addAll(com.walpro.autobuilder.goal.IntentCheck.missing(input.content(), named, placed, tree, startClasses,
                        path -> typeAsItWas(dir, path, input.addedAt()),
                        stillDoneCheck == null ? null : this::stillDoneCached,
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
    private StillDoneCheck stillDoneCheck;

    /** T1-GV: verdicts by question -- closure is checked again and again on a tree that has not changed. */
    private final Map<String, StillDoneCheck.StillDoneVerdict> stillDoneVerdicts =
            new java.util.concurrent.ConcurrentHashMap<>();

    private StillDoneCheck.StillDoneVerdict stillDoneCached(
            String type, String intent, String original, Map<String, String> code) {
        String key = type + "\n" + java.util.Objects.hashCode(intent) + "\n" + original.hashCode() + "\n" + code.hashCode();
        var cached = stillDoneVerdicts.get(key);
        if (cached != null) return cached;
        GoalEntity root = tree.rootGoalEntity();
        var verdict = stillDoneCheck.stillDone(new com.walpro.autobuilder.port.CapabilityRunner.Scope(
                tree.cycleContext == null ? "completion-edge" : tree.cycleContext.cycleName(),
                root == null ? List.of() : List.of(root.getId())), type, intent, original, code);
        // An unreadable answer is asked again next time rather than kept.
        if (verdict.verdict() != StillDoneCheck.StillDone.UNKNOWN) {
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
                    .sorted(java.util.Comparator.comparingLong(RequirementsView::cycleMillis)).toList();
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
}
