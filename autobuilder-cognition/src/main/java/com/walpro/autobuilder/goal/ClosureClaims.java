package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.build.BlockerTypes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalProgressApplicationResult;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
/**
 * Whether what a goal is closing on holds: the intent check for its own work items, the observation a gate item was
 * raised for, then the criteria the specification states (authored ones are reported, not asserted). A refused closure
 * is recorded on the goal, and an attributed refusal becomes a repair item through {@link WorkItemIntake}. Every goal
 * it reads is the goal tree's and every write the goal commands'.
 */
@org.springframework.stereotype.Component
@com.walpro.autobuilder.platform.StateHolder(value = com.walpro.autobuilder.platform.StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "a closure the observation saw served cleanly, held until the closure that consumes it")
public class ClosureClaims {
    /** Logged under the planner's name, as before the move, so run analysis and the watches find the same lines. */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ClosureClaims.class);

    private final GoalTree tree;
    private final GoalCommands commands;
    private final WorkItemIntake workItems;
    private final ClosureRefusals refusals;
    private final RequirementsView requirements;

    /** T4-CU: the closure-claim verifier; absent where no implementation understands the target. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.ClosureClaimVerifier closureClaimVerifier;

    /** T4-AN-8: the runnable-artifact gate; optional. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    com.walpro.autobuilder.build.PackageGate packageGate;

    /**
     * T1-HN: items whose closure re-check just saw the application serve cleanly. The observation is the evidence the
     * journal closes such an item on; every re-check replaces it, and the closure consumes it.
     */
    private final java.util.Map<String, java.util.Map<String, String>> servedCleanly = new java.util.HashMap<>();

    /**
     * T1-HN: the published inputs on which this item's last closure re-check saw the application serve cleanly, if it
     * did (T4-MG: the observation is evidence only for those inputs); asking consumes it.
     */
    java.util.Optional<java.util.Map<String, String>> consumeServedCleanly(String goalId) {
        return java.util.Optional.ofNullable(servedCleanly.remove(goalId));
    }

    public ClosureClaims(GoalTree tree, GoalCommands commands, WorkItemIntake workItems, ClosureRefusals refusals,
                         RequirementsView requirements) {
        this.tree = tree;
        this.commands = commands;
        this.workItems = workItems;
        this.refusals = refusals;
        this.requirements = requirements;
    }

    /**
     * T4-CU: turns a refuted closure claim into work the loop can pick up.
     *
     * <p><b>This is the ticket's DoD and it was unreachable until the port named the criteria.</b>
     * The refusal used to log, clear the bank and return — so a correctly diagnosed defect left
     * nothing pointing at it, and the next cycle re-derived the same claim from scratch. The work
     * item's done-when is the refuted criteria THEMSELVES, which is only sayable now that they
     * arrive as data.
     *
     * <p><b>Nothing is injected for an unattributed refutation</b> — an artifact that will not boot
     * is the build gates' problem and they raise their own items; a work item saying only "this
     * claim is false" would re-ask the same question through a costlier channel, which is the trap
     * the nodiff escalation records.
     *
     * <p><b>MARKER FIRST, CRITERIA SECOND.</b> {@code setAcceptanceCriteria} stamps the
     * per-criterion binding and asks {@code isFromCriteriaGate}; written the other way round the
     * guard reads a map with no marker yet, concludes "gate-owned BUILD_FIX", and stamps the
     * specification's own words AUTHORED. Same ordering hazard as the T4-BP-3 site.
     */
    void injectClaimRefutationRepair(String goalId, ClaimRefutation refutation) {
        if (goalId == null || refutation == null || !refutation.isAttributed()) return;
        GoalEntity root = tree.rootGoalEntity();
        if (root == null) return;

        // T4-CU 2026-09-20: a repair item that is ITSELF refused must not clone itself. Its
        // done-when IS the refuted criteria, so a refusal means the repair has not landed yet —
        // the item should keep being worked, not spawn a twin. Measured in run
        // 2026-09-20_09-43-23: three identical items in 100 seconds, one per refusal, until the
        // run was stopped; half the goal tree was duplicates.
        // T2-ET widened this from the criteria gate to every gate: a boot-gate item refused on the
        // criteria it quotes is in the same position — its done-when IS those criteria.
        GoalEntity refused = tree.goals.get(goalId);
        if (refused != null && BlockerTypes.isFromGate(refused)) {
            log.info("T4-CU: {} is itself a gate-raised repair item — not injecting a twin;"
                    + " the existing item stays the work", goalId);
            return;
        }

        // T4-CU 2026-09-20: the description is built from the CRITERIA, not from the refutation's
        // prose. The prose embeds the probe's temporary fixture path
        // (/tmp/boot-gate-fixture<random>), so every injection was textually unique and the
        // similarity dedup in injectCoverageGaps could never match one against the next. The
        // criteria are the planner's own words and stable across probe runs, which is what makes
        // dedup work — and they are already this item's done-when, so there is one source rather
        // than two. The volatile detail stays in the log, where it belongs.
        CoverageReviewResult injected = workItems.injectCoverageGaps(root, List.of(
                "[BUILD_FIX] The running artifact contradicts acceptance criteria this work item"
                        + " closed on — repair the code so they hold: "
                        + String.join("; ", refutation.refutedCriteria())), true);
        if (injected.injected().isEmpty()) {
            log.info("T4-CU: no repair item injected for {} — the gap was deduped or limited", goalId);
            return;
        }
        for (String id : injected.injectedIds()) {
            commands.updateWorkItem(id, item -> item.withOriginatingGate(BlockerTypes.GATE_CRITERIA));
            commands.setAcceptanceCriteria(id, refutation.refutedCriteria());
        }
        log.warn("T4-CU: {} closure refused and a repair item injected for {} refuted criterion(s)",
                goalId, refutation.refutedCriteria().size());
    }

    /** T4-CU: so the first closure of a run says out loud whether the check is even wired. */
    private boolean closureVerifierPresenceReported;

    /**
     * Whether the running artifact refutes what this goal is closing on.
     *
     * <p>Deliberately swallows failure: an exception from booting or probing is not evidence that
     * a criterion is false, and a verifier that can fail closed would block closure on its own
     * defects. The worst case is that the check does not run, which is where the loop already was.
     */
    Optional<ClaimRefutation> refuteClosureClaim(String goalId) {
        // T1-GV: the work item an intent-check refusal raised is judged by that check, not by the evaluation -- the two
        // disagreed in gradient-flower-field-2 (completed, refused, reopened). Before the verifier: it needs none.
        Optional<ClaimRefutation> intent = refuteIntentCheckItem(goalId);
        if (intent.isPresent()) return intent;
        // Without this, a run in which the verifier bean was absent looks exactly like one in
        // which every closure happened to carry no executable criterion — both are silence. That
        // ambiguity already cost a reading of run 2026-08-01_00-23-26, where four closures passed
        // with nothing logged and the log could not say which case it was.
        if (!closureVerifierPresenceReported) {
            closureVerifierPresenceReported = true;
            log.info("T4-CU: closure-claim verification is {}",
                    closureClaimVerifier == null ? "NOT wired — closures are unchecked" : "wired");
        }
        if (closureClaimVerifier == null) return Optional.empty();
        GoalEntity g = tree.goals.get(goalId);
        if (g == null || g.getMetadata() == null) return Optional.empty();
        // T2-ET: a work item the boot gate raised is a claim about an OBSERVATION, and it
        // usually declares no criteria — so the check below abstained and a model score was the
        // only thing that closed it. Ask the observation first; the criteria, if any, still
        // follow.
        Optional<ClaimRefutation> observed = refuteOriginatingObservation(g);
        if (observed.isPresent()) return observed;
        Object raw = g.getAcceptanceCriteria();
        if (!(raw instanceof List<?> l) || l.isEmpty()) {
            // INFO, not DEBUG: this is the THIRD way this check can be silent, and until
            // 2026-09-17 it was the only one invisible. The bean-absent case got the presence
            // line above for exactly this reason ("both are silence"), and the
            // nothing-executable case already logs at INFO -- but a closure declaring NO
            // criteria exited here unseen, and it is the MAJORITY case: 4 of 6 closures in run
            // 2026-09-17_23-01-39. So a run could not distinguish "the verifier was never
            // reached" from "it was reached and had nothing to check", which is precisely the
            // ambiguity that made this ticket's own "5 runs, never executed" unreadable.
            log.info("T4-CU: {} declares no acceptance criteria — nothing to check", goalId);
            return Optional.empty();
        }
        // T3-CC: an AUTHORED criterion may be reported, never asserted against the artifact.
        //
        // The binding stamp was consulted at four closure-side sites and none on the verification
        // side, so a criterion the loop wrote beyond the specification could not block closure and
        // was still probed -- and a correct artifact that answers the SPECIFIED behaviour is then
        // recorded as contradicting an obligation nobody stated. Measured on the graph: of 97
        // distinct criteria naming a pattern input, 27 assert an error status the seed never
        // states for that endpoint.
        //
        // Filtered HERE rather than inside the verifier: this class already owns the stamp and its
        // one reader, so the invariant keeps its single home and the verifier stays ignorant of
        // goal metadata. Index is 1-based to match stampCriteriaBinding.
        List<String> all = l.stream().map(String::valueOf).toList();
        List<String> criteria = new ArrayList<>();
        List<String> elaboration = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            (CriteriaBinding.isAuthored(g, i + 1) ? elaboration : criteria).add(all.get(i));
        }
        if (!elaboration.isEmpty()) {
            // Reported, so the elaboration rate can be watched. Deliberately NOT scored: rewarding
            // it would pay the loop to invent obligations, which it already does often enough.
            log.info("T3-CC: {} — {} of {} criterion(s) are AUTHORED beyond the specification and "
                            + "are reported rather than exercised: {}",
                    goalId, elaboration.size(), all.size(), elaboration);
        }
        if (criteria.isEmpty()) {
            log.info("T3-CC: {} declares only AUTHORED criteria — nothing the specification "
                    + "requires is left to check, so no package build and no boot is bought", goalId);
            return Optional.empty();
        }
        try {
            // T4-DK: the specification travels with the question. A criterion naming a declared
            // operation rather than a literal invocation can only be turned into a probe against
            // the surface the specification itself states, and the verifier used to be handed an
            // empty string — which left every criterion on a target with no network surface
            // unexercisable and the check silently abstaining at every closure. The planner still
            // forms no opinion about these words; it passes the ones it was given.
            String specText = commands.purpose().specification();
            return closureClaimVerifier.refute(goalId, criteria, specText);
        } catch (RuntimeException e) {
            log.warn("T4-CU: closure-claim check for {} failed ({}) — treating as unchecked, not as refuted",
                    goalId, e.toString());
            return Optional.empty();
        }
    }

    /**
     * T2-ET: the originating gate's vote on the closure of an item it raised.
     *
     * <p>T4-CC gave the gate precedence over the model for accepting a MUTATION on such an item;
     * nothing gave it a say in closing the item itself. Measured over the September archive: 45
     * boot-gate items closed by score, none by the gate, and of the 37 whose next observation
     * could be classified, 9 were followed by the very defect they named. The self-check does not
     * re-raise a finding identical to its last one, so each of those nine was lost for the rest of
     * the run rather than re-queued.
     *
     * <p>Read through the claim the injector stamped (T4-DW's {@code BOOT_CLAIM_KEY}), never
     * through the item's prose: a whole-artifact item is re-observed for the same defect; an item
     * quoting contradicted criteria has those criteria probed again; an archive-entry-point item
     * is checked against the build config and the jar (T4-DW). An entry-point item carries
     * its own criterion and is answered below by the ordinary path. An unstamped item is left to
     * that path too.
     */
    private Optional<ClaimRefutation> refuteOriginatingObservation(GoalEntity g) {
        servedCleanly.remove(g.getId());
        var item = g.getPlanning().workItemOrEmpty();
        if (!BlockerTypes.GATE_BOOT.equals(item.originatingGate())) {
            return Optional.empty();
        }
        String claim = item.claim();
        String specText = commands.purpose().specification();
        try {
            if (BlockerTypes.CLAIM_SERVES.equals(claim)) {
                var recheck = closureClaimVerifier.recheckObservedDefect(g.getId(), g.getDescription(), specText);
                if (recheck.servedCleanly()) servedCleanly.put(g.getId(), recheck.observedInputs());
                return recheck.reproduced();
            }
            if (BlockerTypes.CLAIM_CRITERION.equals(claim)
                    && !item.claimedCriteria().isEmpty()) {
                return closureClaimVerifier.refute(g.getId(), item.claimedCriteria(), specText);
            }
            // T4-DW: the archive's missing entry point is answered by the build config and the jar,
            // not by a launch. Closing on a score while that evidence is absent is the hole T2-ET
            // closed for the other claims; an absent answer (no gate, nothing readable) refuses too,
            // because an abstention is not a pass.
            if (BlockerTypes.CLAIM_ARCHIVE_ENTRY_POINT.equals(claim)
                    && (packageGate == null || !packageGate.archiveEntryPointDeclared())) {
                return Optional.of(ClaimRefutation.archiveEntryPoint(
                        "the packaged archive still declares no entry point, and the build config does not"
                        + " declare the one the sources name"));
            }
        } catch (RuntimeException e) {
            log.warn("T2-ET: originating-observation check for {} failed ({}) — treating as unchecked",
                    g.getId(), e.toString());
        }
        return Optional.empty();
    }

    /**
     * Leaves the goal ACTIVE and records why, instead of closing it on a claim the artifact
     * contradicts.
     *
     * <p>The goal is left where it was rather than pushed to a failure state: the work is genuinely
     * unfinished, and ACTIVE is the truthful description of unfinished work. If the loop repairs
     * the defect the next closure attempt passes this check and proceeds normally; if it never
     * does, the ordinary exhaustion path retires the goal as GIVEN_UP — which is a true statement
     * about the run, where COMPLETED would have been a false one.
     */
    GoalProgressApplicationResult refuseClosure(String goalId, ClaimRefutation refutation) {
        recordRefutedClosure(goalId, refutation);
        return new GoalProgressApplicationResult(goalId, false, tree.current.id(), tree.current.id(), false);
    }

    /**
     * Logs the refusal and records it (behaviour event, stuck ledger), for both completion paths. T4-MJ: the
     * contradiction is no longer also stored on the goal -- nothing read it there.
     */
    void recordRefutedClosure(String goalId, ClaimRefutation refutation) {
        String contradiction = refutation.description();
        log.warn("T4-CU: refusing to close {} — the running artifact contradicts its own acceptance"
                + " criteria: {}", goalId, contradiction);
        refusals.recordClosureRefusal("T4-CU", goalId, contradiction,
                refutation.refutedCriteria());
    }

    /** T1-GV: an intent-check work item stays open while the intent check still finds something missing. */
    private Optional<ClaimRefutation> refuteIntentCheckItem(String goalId) {
        GoalEntity g = tree.goals.get(goalId);
        if (!com.walpro.autobuilder.goal.IntentCheck.isWorkItem(g)) {
            return Optional.empty();
        }
        List<com.walpro.autobuilder.goal.IntentCheck.Missing> still = requirements.inputTypesUnused();
        if (still.isEmpty()) {
            log.info("T1-GV: intent-check work item {} -- the intent check passes now", goalId);
            return Optional.empty();
        }
        String description = "the intent check still refuses: " + String.join("; ",
                still.stream().map(com.walpro.autobuilder.goal.IntentCheck.Missing::missing).toList());
        log.warn("T1-GV: intent-check work item {} NOT completed -- {}", goalId, description);
        return Optional.of(new ClaimRefutation(description,
                still.stream().map(com.walpro.autobuilder.goal.IntentCheck.Missing::criterion).toList()));
    }
}
