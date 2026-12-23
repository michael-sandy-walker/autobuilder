package com.walpro.autobuilder.build;

import com.walpro.autobuilder.capability.api.VerificationCapability;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.run.goal.ClaimRefutation;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * T4-BV: execution-observation gate at the completion edge. The package gate proves the artifact
 * assembles; the test gate proves its own tests pass (and abstains when there are none — the
 * common case); NOTHING ever runs the artifact. Ground truth from the preserved corpus: false
 * completion #2 (2026-07-02) shipped a jar that died at launch, and the two fulfilled runs of
 * 2026-07-02/03 shipped jars whose spec-named endpoints were formally present but unreachable at
 * runtime — every one of those defects was found only by a manual boot-and-probe after the run.
 * This gate mechanizes that ritual: launch the packaged artifact once, verify it completes the
 * way its specification asks, probe the spec-declared parameterless GET endpoints live, and exercise the
 * spec-declared path-variable-free POST endpoints with synthesized bodies (T4-CB — the fourth
 * false-completion sighting fulfilled with a POST crashing on an id cast that no gate had ever
 * exercised; only a 5xx or connection death on a write blocks, never a 4xx).
 *
 * <p>Same cost discipline as the sibling gates: runs ONCE per completion claim, never per-cycle.
 * The start itself is the verifier's ({@link TreeVerification}; the built-in one uses {@link ArtifactLauncher}).
 *
 * <p><b>Two completion models, and the gate does not assume one.</b> An artifact whose
 * specification names a served surface completes by becoming ready and STAYING UP; we tear it
 * down, so its exit status is ours rather than its own. An artifact whose specification names no
 * served surface completes by RUNNING AND TERMINATING; its exit status is the channel it reports
 * through. Which model applies is decided by what the specification asked for, before the exit
 * status is read — a terminating artifact is not a crashed one, and this gate has no expectation
 * to judge its status against (that expectation is a criterion, and criteria are still stated as
 * a response status; see T4-DD item 2).
 *
 * <p>Blocks (returns a work-item summary) only where the specification named a served surface:
 * when the process exits at startup, when it never serves HTTP, or when a spec-named probeable
 * endpoint answers 404/5xx at runtime. Abstains (empty) on: gate or build executor disabled, no
 * packaged artifact found, an artifact older than the sources (no fresh packaging observation —
 * never judge old code), and any outcome of an artifact whose spec names no served surface — no
 * observation is never treated as failure.
 */
@Component
public class BootGate {

    private final boolean enabled;
    private final BuildExecutor buildExecutor;
    private final TreeVerification verification;

    @Value("${file.base-path}")
    @Setter
    private String fileBasePath;

    /**
     * T6-J: optional cost tracking. This gate launches a JVM with a readiness wait of up to 60s, and until it was
     * timed 70 of a run's 89 minutes could not be attributed.
     */
    @Autowired(required = false)
    @Setter
    private BuildCostTracker buildCostTracker;

    /** T2-FQ (c): what the newest look at the published project saw, for the planner; optional in narrow tests. */
    @Setter
    @Autowired(required = false)
    private ObservedBehaviour observedBehaviour;

    public BootGate(
            // Whether the completion edge starts the packaged artifact to check it boots.
            @Value("${autobuilder.build.boot-gate.enabled:true}") boolean enabled,
            BuildExecutor buildExecutor, TreeVerification verification) {
        this.enabled = enabled;
        this.buildExecutor = buildExecutor;
        this.verification = verification;
    }

    /** T1-GH: whether the completion edge starts the packaged artifact at all -- read by the capability manifest. */
    public boolean isLive() {
        return enabled && buildExecutor.isEnabled();
    }

    /** Why the start check may not be asked although it is switched on; empty when it may. */
    public Optional<String> withheld() {
        return isLive() ? verification.withheld() : Optional.empty();
    }

    /**
     * T4-DW: what the gate POSITIVELY established, rather than only what it refuted.
     *
     * <p>Every prose overload above answers with the problem and {@code Optional.empty()} for
     * "clean" — and this class returns that same empty for eleven abstentions: no packaged
     * artifact, an artifact older than the sources, no free port, an unlaunchable command, a
     * process that could not be spawned, a long-running process the specification expects nothing
     * of. A caller that retires work on an empty is retiring it on "nothing was observed" as often
     * as on "nothing was wrong", which is the completion-edge error this project has already paid
     * for ([[project-false-completion-2]]).
     *
     * <p>{@code launchedAndServed} is set only on the path where the process started, answered
     * HTTP, and every endpoint the specification names was probed without a failure.
     * {@code criteriaObservedPassing} holds the acceptance criteria that were actually executed
     * against the running artifact and matched — never the ones that were skipped, unparsed or
     * left unobserved, which are about half of them in the field.
     *
     * <p>{@code failingApart} names the endpoints that fail when they are all that does: the artifact runs, no asked
     * criterion is refuted, and none was kept from being judged by a request before it.
     */
    public record BootObservation(boolean launchedAndServed,
                                  List<String> criteriaObservedPassing,
                                  List<String> claimsObservedPassing,
                                  long criterionProbeMs,
                                  Optional<ClaimRefutation> refutation,
                                  List<String> failingApart) {

        public BootObservation(boolean launchedAndServed, List<String> criteriaObservedPassing,
                               List<String> claimsObservedPassing, long criterionProbeMs,
                               Optional<ClaimRefutation> refutation) {
            this(launchedAndServed, criteriaObservedPassing, claimsObservedPassing, criterionProbeMs, refutation, List.of());
        }

        public static BootObservation abstained() {
            return new BootObservation(false, List.of(), List.of(), 0L, Optional.empty());
        }

        /** True when the artifact was seen to run and serve what the specification names. */
        public boolean servesCleanly() {
            return launchedAndServed && refutation.isEmpty();
        }

        /**
         * True when the artifact was seen to run and answer every endpoint the specification names, and what
         * refuted it, if anything, is a set of NAMED criteria -- a claim of its own, raised as its own item
         * ({@code CLAIM_CRITERION}) by the same observation.
         *
         * <p>firestarter-controllers run 2026-11-22_22-06-20: the "application exits immediately" item stayed open
         * after the application served, because the one look that saw it serve (22:24) also refuted a criterion of
         * {@code POST /loans}. The loop went on working the open item; at 22:35 it rewrote the error mapping under
         * that item's description and turned six 404/409/422 answers into 400 -- 23/23 at 20 minutes, 17/23 at the
         * deadline, no GOAL_FULFILLED. A refutation that names no criterion (an exit, an endpoint failing, a process
         * that never answers) still retires nothing.
         */
        public boolean servesWithCriteriaOwnedElsewhere() {
            return launchedAndServed && refutation.map(ClaimRefutation::isAttributed).orElse(true);
        }

        /** True when this criterion was executed against the running artifact and passed. */
        public boolean observedPassing(String criterion) {
            return criterion != null && criteriaObservedPassing.contains(criterion);
        }

        /**
         * True when this CLAIM was executed against the running artifact and held.
         *
         * <p>The same evidence as {@link #observedPassing}, keyed by what was asserted rather
         * than by the words that asserted it. Two authors state one requirement differently —
         * a specification renders "GET /members/{} returns HTTP 200 — when the member exists"
         * while a work item states "GET /members/{id} returns HTTP 200 with the member body when
         * the member exists" — and a reader matching prose concludes the second was never
         * observed. Both parse to one assertion, so the assertion is what is recorded.
         *
         * <p>Claims are produced by the criterion parsers, one per target shape, so this answers
         * for an artifact that serves and for one that terminates without either kind of caller
         * knowing which it is holding.
         */
        public boolean observedClaimPassing(String claim) {
            return claim != null && claimsObservedPassing.contains(claim);
        }
    }

    /**
     * A look at the project's own artifact, recorded nowhere; {@link #observeForClosure} and
     * {@link #observeCandidate} are for the answers something rests on.
     *
     * @param allowModelFallback whether the model may work out how a criterion is asked when nothing deterministic can:
     *                           minutes, so not inside a cycle (T4-CY, T4-DB)
     */
    public BootObservation observeBootsAndServes(String cycleId, String specText, List<String> behaviouralCriteria,
                                                 boolean allowModelFallback) {
        return observe(null, new CapabilityRunner.Scope(cycleId, List.of()), false, specText, behaviouralCriteria,
                allowModelFallback);
    }

    /** The project's own artifact, for a goal that closes on the answer: an attempt for {@code scope}'s goal. */
    public BootObservation observeForClosure(CapabilityRunner.Scope scope, String specText,
                                             List<String> behaviouralCriteria, boolean allowModelFallback) {
        return observe(null, scope, true, specText, behaviouralCriteria, allowModelFallback);
    }

    /** The artifact built in the candidate tree, for an acceptance that rests on the answer. */
    public BootObservation observeCandidate(Path tree, CapabilityRunner.Scope scope, String specText,
                                            List<String> behaviouralCriteria) {
        return observe(tree, scope, true, specText, behaviouralCriteria, false);
    }

    private BootObservation observe(Path candidate, CapabilityRunner.Scope scope, boolean decides, String specText,
                                    List<String> behaviouralCriteria, boolean allowModelFallback) {
        if (!isLive()) return BootObservation.abstained();
        long t0 = System.nanoTime();
        try {
            Path tree = (candidate != null ? candidate : Path.of(buildExecutor.resolveWorkingDir(fileBasePath)))
                    .toAbsolutePath().normalize();
            var request = new VerificationCapability.Request(VerificationCapability.Check.START, tree.toString(),
                    scope.cycle(), specText, behaviouralCriteria, allowModelFallback);
            var observation = observationOf(decides ? verification.decide(request, scope) : verification.look(request));
            if (candidate == null) recordLookAtPublishedTree(tree, observation);
            return observation;
        } finally {
            if (buildCostTracker != null) {
                buildCostTracker.record(scope.cycle(), "boot-gate", (System.nanoTime() - t0) / 1_000_000L);
            }
        }
    }

    private static BootObservation observationOf(VerificationCapability.Answer answer) {
        return switch (answer) {
            case VerificationCapability.Passed passed -> observationOf(passed.seen(), Optional.empty());
            case VerificationCapability.Failed failed -> observationOf(failed.seen(), Optional.of(
                    new ClaimRefutation(failed.reason(), failed.seen().criteriaRefuted(), failed.claim())));
            case VerificationCapability.NotMeasured unmeasured -> BootObservation.abstained();
        };
    }

    private static BootObservation observationOf(VerificationCapability.Observed seen, Optional<ClaimRefutation> refutation) {
        return new BootObservation(seen.serves(), seen.criteriaMet(), seen.claimsMet(), seen.askedMs(), refutation,
                seen.failingApart());
    }

    private void recordLookAtPublishedTree(Path tree, BootObservation observation) {
        if (observedBehaviour == null) return;
        if (!observation.launchedAndServed() && observation.refutation().isEmpty()) return;   // nothing was looked at
        String what = observation.refutation().map(r -> "it was refuted -- " + truncatedLook(r.description()))
                .orElse("it served, and nothing the specification states was refuted.");
        observedBehaviour.lookedAtRunningApplication(what, ObservedBehaviour.mainDigestOnDisk(tree));
    }

    private static String truncatedLook(String text) {
        return text == null ? "" : text.length() <= 400 ? text : text.substring(0, 400) + "...";
    }
}
