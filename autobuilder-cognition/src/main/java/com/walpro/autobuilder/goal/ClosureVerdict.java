package com.walpro.autobuilder.goal;

import java.util.List;

/**
 * What root closure decided in one attempt, before anything is applied (T4-MD step 3, option A):
 * {@link ClosureEvaluator} judges, {@code RootClosure} applies the verdict through the planner's goal commands.
 */
sealed interface ClosureVerdict {

    /**
     * A check refused closure; the refusal is recorded.
     *
     * @param gate            the check, as named in the log and the closure-refusal event
     * @param failure         what it observed
     * @param repair          the work item that answers it; null when the check repaired the project's files itself
     *                        and the next cycle rebuilds
     * @param refutedCriteria the criteria the refusal names; empty when it names none
     */
    record Refusal(String gate, String failure, Repair repair, List<String> refutedCriteria) implements ClosureVerdict {
        public Refusal {
            refutedCriteria = List.copyOf(refutedCriteria);
        }
    }

    /**
     * Coverage refused (T2-EI D2, T4-CV): what the specification names is not built. Each gap becomes a work item;
     * an item's criteria follow from its wording as created, since a gap may land as a new item (its wording
     * normalized) or reopen a given-up twin.
     *
     * @param workItems         the gaps, the missing entry point first
     * @param entryPointMissing whether the artifact cannot start (no application source declares an entry point)
     * @param criteriaFor       an item's criteria from its wording; empty to leave them
     */
    record CoverageGaps(List<String> workItems, boolean entryPointMissing,
                        java.util.function.Function<String, List<String>> criteriaFor) implements ClosureVerdict {
        public CoverageGaps {
            workItems = List.copyOf(workItems);
        }
    }

    /**
     * The attempt stops without a refusal: a check repaired the project's files, and the next cycle decides again on
     * the rebuilt tree.
     */
    record Deferral(String reason) implements ClosureVerdict {}

    /**
     * The work item a refusal asks for.
     *
     * @param description     the item's wording
     * @param gateObservation whether it records a check's own observation (a planner may not retire it)
     * @param criteria        its acceptance criteria -- the requirement, not the captured output; empty for none
     * @param originatingGate the check that re-decides its fixes (T4-CC)
     * @param claim           what the item claims of the artifact, for the observation that retires it (T4-DW);
     *                        null for none
     */
    record Repair(String description, boolean gateObservation, List<String> criteria, String originatingGate,
                  String claim) {
        public Repair {
            criteria = List.copyOf(criteria);
        }
    }
}
