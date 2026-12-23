package com.walpro.autobuilder.build;

import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.build.ClosureClaimVerifier.DefectRecheck;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.walpro.autobuilder.structure.EndpointPaths;
import java.util.List;
import java.util.Optional;
import com.walpro.autobuilder.run.goal.ClaimRefutation;

/**
 * T4-CU: the target-side half of {@link ClosureClaimVerifier} — executes a work item's criteria
 * against the running artifact when the loop claims they hold.
 *
 * <p><b>Placement, which is the whole ticket.</b> The capability already existed: {@link BootGate}
 * boots the artifact and executes behavioural criteria, and {@link DeterministicProbeSynthesizer}
 * builds the requests without a model call. It hung off the closure edge alone — the run-level
 * "is everything finished" question — so a single work item could close falsely and the probe would
 * only notice much later, if the run ever reached that edge at all. Nothing probed a subgoal's
 * criteria at the moment that subgoal was marked done. That is what this adds; no new detector.
 *
 * <p><b>Cost, measured before building.</b> Package gate 3.0 s and boot gate 2.6 s per firing
 * (T6-J's per-category timing). Across 32 run corpora 150 of 452 closed subgoals carry a criterion
 * that can be executed at all, so this fires roughly 5 times in a run — under 30 seconds against a
 * 90-minute budget. The other two thirds cost nothing: the parser rejects their criteria before any
 * process starts.
 *
 * <p><b>Ordering is deliberately cheapest-first</b>, the same discipline as the compile probe ahead
 * of the evaluator: reject unexecutable criteria in memory, then consult the last compile result,
 * then package, then boot. Each step can only lose a check, never invent one.
 */
@Slf4j
@Component
public class BehaviouralClosureVerifier implements ClosureClaimVerifier {

    /**
     * T4-CU residual (1): whether a criterion the DETERMINISTIC synthesizer cannot build a probe
     * for may fall back to the model at this edge.
     *
     * <p><b>It was designed on and shipped off, and nobody noticed for seven weeks.</b> `BootGate`
     * reserves the fallback for the completion edge in as many words — <i>"Only the completion
     * edge should pass true … the other three run per cycle and must keep the deterministic-only
     * path"</i> — and this class IS that edge, yet it reached the gate through the overload that
     * passes {@code false}. Zero of the four production callers enabled it, which is why the
     * residual reads "synthesis has never met the local model": nothing ever asked it to.
     *
     * <p><b>The bounded hazard, stated because it is exactly at its limit.</b> `BootGate` caps the
     * fallback at 5 calls per sweep, and `LlmCircuitBreaker` opens on 5 consecutive failures — the
     * same number. So one sweep against an unhealthy model is precisely enough to open the
     * breaker, which is how run {@code 2026-08-05_20-58-50} died. Two things have changed since:
     * T1-FD made opens timed and self-recovering, and T1-FL made a breaker-caused PAUSE resume
     * when the cooldown elapses. Neither has been exercised in the field — there has not been a
     * breaker-terminal run in the 71 since — so the protection is dormant rather than proven,
     * and that is the reason this is a property and not a constant.
     */
    @Value("${autobuilder.goal.closure-probe-model-fallback:true}")
    private boolean modelFallbackAtClosure = true;

    private final PackageGate packageGate;
    private final BootGate bootGate;
    private final ExercisableCriterionQuery exercisableCriterionQuery;

    public BehaviouralClosureVerifier(PackageGate packageGate, BootGate bootGate,
                                      ExercisableCriterionQuery exercisableCriterionQuery) {
        this.packageGate = packageGate;
        this.bootGate = bootGate;
        this.exercisableCriterionQuery = exercisableCriterionQuery;
    }


    /** Test seam — production wires the field value. */
    public void setModelFallbackAtClosure(boolean on) { this.modelFallbackAtClosure = on; }

    @Override
    public Optional<ClaimRefutation> refute(String goalId, List<String> criteria, String specText) {
        if (criteria == null || criteria.isEmpty()) return Optional.empty();

        // Only criteria some probe can be BUILT for are worth booting the artifact. Filtering here
        // rather than inside the gate keeps the expensive steps behind a decision made in memory:
        // two thirds of closures stop at this line having spent nothing.
        //
        // T1-FW: this asks whether the criterion is exercisable, not merely whether it parses. A
        // requirement naming an input pattern nothing can ground parses cleanly and is then
        // abstained on by the synthesizer — so asking `parse` let a claim whose criteria were ALL
        // of that kind past this line and buy a package and a boot before probing nothing at all.
        //
        // T4-DK: the question is asked for EVERY target shape, through one home. It used to be
        // `BehaviouralCriterionParser.exercisable` alone, which reads a verb-and-path mention and
        // so can only answer for an artifact that serves. On a target with no network surface the
        // list came back empty at every closure and this check abstained every time — while the
        // capability to exercise exactly that target sat one call away inside the gate below.
        List<String> executable = exercisableCriterionQuery.exercisable(criteria, specText);
        if (executable.isEmpty()) {
            // Two thirds of closures land here. Logged so a run with no closure checks can be read
            // as "nothing was executable" rather than "the check never ran".
            log.info("T4-CU: {} closure claim not checked — none of its {} criterion(s) can be executed",
                    goalId, criteria.size());
            return Optional.empty();
        }

        var scope = new CapabilityRunner.Scope("closure-" + goalId, List.of(goalId));
        if (packageGate.observePackageable(scope).blocker().isPresent()) {
            // A tree that will not package is the build machinery's problem and has its own gates.
            // Refusing the closure here would block on an unrelated defect.
            log.info("T4-CU: cannot check {} closure claim — the artifact is not packageable", goalId);
            return Optional.empty();
        }

        // The verdict stays scoped to THIS work item's criteria, which is why only `executable`
        // is offered: the question is not "does this artifact satisfy the specification" — the
        // closure edge already asks that — but "does it satisfy the claims this work item is
        // closing on". The gate iterates the criteria it is handed and no others.
        //
        // T4-DK: specText is now PASSED, where an empty string used to be. The reasoning for the
        // empty string was checked rather than assumed, and it was checked against one half of the
        // gate — "the deterministic synthesizer takes only the assertion and the artifact tree, it
        // never reads the specification" is true of the request synthesizer and false of the
        // command one, which derives the declared surface and the worked input example from the
        // specification and can build nothing without them. So a blank spec did not merely lose a
        // little context on a non-serving target; it made the whole command half inert.
        //
        // Passing the real text does not widen the verdict. The spec-declared endpoint set BootGate
        // derives from it decides only whether a NON-SERVING artifact counts as a failure, and a
        // specification with no endpoints in it declares none — so a target that was never meant to
        // serve still yields no opinion on that axis. The expectation self-gates on the
        // specification's own markers rather than on a flag anyone has to remember to set.
        BootGate.BootObservation seen = bootGate.observeForClosure(scope, specText, executable, modelFallbackAtClosure);
        Optional<ClaimRefutation> contradiction = seen.refutation();
        if (contradiction.isPresent() && !seen.failingApart().isEmpty() && !namesAny(criteria, seen.failingApart())) {
            // T1-IF: what fails is no claim of this goal. Holding it open for that kept a finished goal ahead of the one
            // that would build the missing endpoint, and the repeated refusal paused the run (2026-12-23_19-28-08, 11/23;
            // three runs before it). The failure has work items of its own, and the root does not close over it.
            log.info("T1-IF: {} closes although {} fail(s): none of its {} criterion(s) names it, and none was contradicted",
                    goalId, seen.failingApart(), criteria.size());
            return Optional.empty();
        }
        if (contradiction.isEmpty()) {
            // Deliberately NOT phrased as "the criteria hold". An empty result means no
            // contradiction was FOUND, which includes the case where the gate could construct no
            // request for any of them — the deterministic synthesizer only builds probes for the
            // rejection statuses (400/404/409), so a criterion asserting a success status is
            // parseable here and unprobeable there. Claiming those held would be this ticket's own
            // false-completion defect, one level up. The gate's own line reports probed/skipped.
            log.info("T4-CU: {} closure claim not contradicted — {} criterion(s) offered to the probe",
                    goalId, executable.size());
            return Optional.empty();
        }

        ClaimRefutation refutation = contradiction.get();
        log.warn("T4-CU: {} was about to be closed on a claim the running artifact refutes — {}"
                        + " (criteria named: {})",
                goalId, refutation.description(), refutation.refutedCriteria().size());
        return contradiction;
    }

    /** Whether one of {@code criteria} is about one of {@code endpoints}, whatever input it states for it. */
    private static boolean namesAny(List<String> criteria, List<String> endpoints) {
        return EndpointPaths.declaredIn(String.join("\n", criteria)).stream().anyMatch(e -> endpoints.contains(e.toString()));
    }

    /**
     * T2-ET: the observation is re-taken the way the self-check took it — package, then launch
     * against the endpoints the specification names — with no criteria, because an item carrying
     * the whole-artifact claim was raised from a finding that attributed none.
     *
     * <p>"Same defect" is identity of the gate's own summary, not similarity. The summary is
     * produced deterministically from what the launch reported, so a defect that persists yields
     * the same sentence; anything else — a different startup failure, one endpoint of two now
     * answering — reads as not reproduced, and closure proceeds as before. That errs toward the
     * old behaviour whenever the two differ at all, which is the direction this interface requires.
     */
    @Override
    public DefectRecheck recheckObservedDefect(String goalId, String observedDefect, String specText) {
        if (observedDefect == null || observedDefect.isBlank()) return DefectRecheck.unobserved();
        var scope = new CapabilityRunner.Scope("closure-" + goalId, List.of(goalId));
        var inputsBefore = publishedInputs();
        if (packageGate.observePackageable(scope).blocker().isPresent()) {
            log.info("T2-ET: cannot re-observe {} — the artifact is not packageable", goalId);
            return DefectRecheck.unobserved();
        }
        BootGate.BootObservation now = bootGate.observeForClosure(scope, specText, List.of(), false);
        // T4-MG: the look is evidence for the inputs it was made on -- the same before the package build and after the
        // launch; a tree that changed in between ties it to none.
        var inputsAfter = publishedInputs();
        var observedOn = inputsBefore.isEmpty() || !inputsBefore.equals(inputsAfter)
                ? java.util.Map.<String, String>of() : inputsBefore;
        Optional<ClaimRefutation> seen = now.refutation();
        if (seen.isPresent() && observedDefect.strip().equals(seen.get().description().strip())) {
            log.warn("T2-ET: {} was about to be closed while the defect it was raised for is still"
                    + " observed — {}", goalId, seen.get().description());
            return new DefectRecheck(seen, false);
        }
        log.info("T2-ET: {} — the defect it was raised for is no longer observed ({})", goalId,
                seen.isPresent() ? "a different one is" : now.servesCleanly() ? "the application serves cleanly"
                        : "the launch abstained");
        return new DefectRecheck(Optional.empty(), now.servesCleanly(), observedOn);
    }

    /** T4-MG: the published tree's input digests, as the journal reads them; empty when they cannot be read. */
    private java.util.Map<String, String> publishedInputs() {
        if (files == null || roles == null) return java.util.Map.of();
        try {
            return CompileProbeWorkspace.inputDigests(files.resolveSecurePath("output"), roles);
        } catch (java.io.IOException | RuntimeException e) {
            log.debug("T4-MG: published inputs unreadable for the closure look: {}", e.toString());
            return java.util.Map.of();
        }
    }

    /** T4-MG: to read the published inputs a closure look is made on; optional in narrow tests. */
    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.platform.FileService files;

    @lombok.Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FileRoleClassifier roles;

}
