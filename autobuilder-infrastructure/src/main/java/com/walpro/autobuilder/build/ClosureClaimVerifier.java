package com.walpro.autobuilder.build;

import java.util.List;
import java.util.Optional;

import com.walpro.autobuilder.run.goal.ClaimRefutation;
/**
 * T4-CU: asks whether a work item's acceptance criteria actually hold, at the moment the loop
 * claims they do.
 *
 * <p><b>The defect this closes.</b> A leaf closes on a model's reading of the source, and
 * {@code transitionGoal(COMPLETED)} then banks every declared criterion as {@code true} whether or
 * not it holds. Measured in run {@code 2026-07-30_21-25-43}: the subgoal "Implement input
 * validation for Book model with title length and ISBN format requirements" closed COMPLETED with
 * criteria stating that {@code POST /books} answers 400 on a too-long title. No validation trigger
 * existed anywhere in the artifact, the endpoint answered 201, and a structural fact saying exactly
 * that was in the prompt twelve times. The closure was false, and it cost more than a wrong tick:
 * the probe later caught the same defect, raised a work item, decomposed it into that very subgoal
 * — which was already marked COMPLETED — and the parent was retired {@code exhausted after 1 cycles
 * without merge}. The loop abandoned a repair it had correctly diagnosed because a leaf lied to it.
 *
 * <p><b>Why this is an interface and not a method on the planner.</b> Executing a criterion means
 * knowing what kind of thing the target is — a request and a response status for one that serves,
 * an invocation and an exit status for one that does not. The goal tree must not learn that; it is
 * already the largest single accumulation of target-domain knowledge in the codebase (T4-DD's
 * inventory). So the planner states the question in its own terms — "is this claim refuted?" — and
 * an implementation that understands the target answers it. This is the first real exercise of the
 * T4-DD seam: requirement extraction and execution live behind it, and nothing about endpoints,
 * statuses or command words crosses back.
 *
 * <p><b>It refutes; it never confirms.</b> Every implementation must return empty unless it has
 * positive evidence that a criterion is false. Absence of evidence — an unparseable criterion, an
 * artifact that will not build or boot, a target it does not understand — is not a refutation, and
 * closure proceeds exactly as it did before. That asymmetry is deliberate: blocking on abstention
 * would stall every work item whose criteria are structural, which is two thirds of them (measured:
 * 150 of 452 closed subgoals across 32 runs carry a criterion that can be executed at all). The
 * check therefore cannot make closure stricter than the evidence it actually has.
 */
public interface ClosureClaimVerifier {

    /**
     * @param goalId   the work item about to be closed, for logging and attribution
     * @param criteria its declared acceptance criteria, verbatim
     * @param specText the specification as stated, or null when the caller has none. Still not
     *                 target-domain knowledge crossing back into the planner: the planner passes
     *                 the words it was given and forms no opinion about them. An implementation
     *                 needs them because a criterion naming a declared operation rather than a
     *                 literal invocation ("count &lt;file&gt; prints … as a bare integer") can only
     *                 be turned into a probe against the surface the specification itself states.
     *                 T4-DK: passing the empty string here made every criterion on a target with no
     *                 network surface unexercisable, so the check abstained at every closure and a
     *                 model reading source was the only evidence left at the completion edge.
     * @return the contradiction when the artifact demonstrably refutes one of {@code criteria} —
     *         its description phrased so the loop can act on it, and the subset of
     *         {@code criteria} that was refuted where the implementation can attribute it — or
     *         empty when it does not, or when nothing could be checked. A failure of the artifact that
     *         touches none of {@code criteria} is no contradiction of them (T1-IF). Empty is "no opinion",
     *         never "verified".
     *         <p>T4-CU: this used to be an {@code Optional<String>}. An implementation probes the
     *         criteria one at a time and so knows which failed; flattening that to one sentence
     *         left the consumer unable to name the criterion without matching prose back to it,
     *         which blocked the repair work item, forced T2-FB to drop a whole criteria bank, and
     *         made refusals uncountable. See {@link ClaimRefutation}.
     */
    Optional<ClaimRefutation> refute(String goalId, List<String> criteria, String specText);

    /**
     * T2-ET: asks whether the observation a work item was RAISED from still holds, at the moment
     * the loop claims the item is done.
     *
     * <p>An item raised from an observation of the running artifact ("the application exits at
     * startup — …") declares no acceptance criteria, so {@link #refute} has nothing to ask and a
     * model score closed it unchecked. Measured over the September archive: 37 such closures whose
     * next observation could be classified, 9 of them followed by the SAME defect — and the
     * observer does not re-raise a finding identical to its last one, so each of those nine was
     * lost rather than re-queued.
     *
     * <p>Same contract as {@link #refute}: it refutes, it never confirms. Only a reproduction of
     * {@code observedDefect} itself counts — a DIFFERENT defect means this item's repair landed
     * and the next one is another item's work, which is how 13 of those 37 closures were right.
     *
     * @return the reproduced defect, if any, and whether the application was seen to serve cleanly
     */
    default DefectRecheck recheckObservedDefect(String goalId, String observedDefect, String specText) {
        return DefectRecheck.unobserved();
    }

    /**
     * What re-taking a work item's originating observation showed.
     *
     * @param reproduced    the item's own defect, observed again -- the closure is refuted
     * @param servedCleanly the application was seen to start and serve every endpoint the specification names, with
     *                      nothing refuted (T1-HN: positive evidence; "not reproduced" alone also covers a launch
     *                      that abstained)
     * @param observedInputs the published inputs the clean observation was made on (T4-MG: a digest per input file,
     *                       the same before and after the look); empty when the look could not be tied to them, and a
     *                       clean observation tied to no inputs closes nothing
     */
    record DefectRecheck(Optional<ClaimRefutation> reproduced, boolean servedCleanly,
                         java.util.Map<String, String> observedInputs) {
        public DefectRecheck {
            observedInputs = observedInputs == null ? java.util.Map.of() : java.util.Map.copyOf(observedInputs);
        }

        public DefectRecheck(Optional<ClaimRefutation> reproduced, boolean servedCleanly) {
            this(reproduced, servedCleanly, java.util.Map.of());
        }

        public static DefectRecheck unobserved() {
            return new DefectRecheck(Optional.empty(), false);
        }
    }
}
