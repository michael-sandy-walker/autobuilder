package com.walpro.autobuilder.goal;

import java.util.List;

/**
 * What root closure decided, before anything is applied (T4-MD step 3, option A): {@link ClosureEvaluator} judges,
 * {@code RootClosure} applies the verdict through the planner's goal commands.
 */
final class ClosureVerdict {
    private ClosureVerdict() {}

    /**
     * A check refused closure.
     *
     * @param gate            the check, as named in the log and the closure-refusal event
     * @param failure         what it observed
     * @param repair          the work item that answers it
     * @param refutedCriteria the criteria the refusal names; empty when it names none
     */
    record Refusal(String gate, String failure, Repair repair, List<String> refutedCriteria) {
        Refusal {
            refutedCriteria = List.copyOf(refutedCriteria);
        }
    }

    /**
     * The work item a refusal asks for.
     *
     * @param description     the item's wording
     * @param gateObservation whether it records a check's own observation (a planner may not retire it)
     * @param criteria        its acceptance criteria; the requirement, not the captured output
     * @param originatingGate the check that re-decides its fixes (T4-CC)
     */
    record Repair(String description, boolean gateObservation, List<String> criteria, String originatingGate) {
        Repair {
            criteria = List.copyOf(criteria);
        }
    }
}
