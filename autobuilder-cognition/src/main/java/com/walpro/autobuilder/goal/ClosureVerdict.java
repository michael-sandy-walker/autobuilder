package com.walpro.autobuilder.goal;

import java.util.List;

/**
 * What root closure decided in one attempt, before anything is applied (T4-MD step 3, option A):
 * {@link ClosureEvaluator} judges, {@code RootClosure} applies the verdict through the planner's goal commands.
 */
sealed interface ClosureVerdict {

    /**
     * A check refused closure.
     *
     * @param gate            the check, as named in the log and the closure-refusal event
     * @param failure         what it observed
     * @param repair          the work item that answers it; null when there is none (the check repaired the
     *                        project's files itself, or no work can answer the refusal)
     * @param refutedCriteria the criteria the refusal names; empty when it names none
     * @param recording       how the refusal is recorded
     */
    record Refusal(String gate, String failure, Repair repair, List<String> refutedCriteria, Recording recording)
            implements ClosureVerdict {
        public Refusal {
            refutedCriteria = List.copyOf(refutedCriteria);
        }

        Refusal(String gate, String failure, Repair repair, List<String> refutedCriteria) {
            this(gate, failure, repair, refutedCriteria, Recording.RECORDED);
        }
    }

    /** How a refusal is recorded. */
    enum Recording {
        /** A closure-refusal event; when its repair cannot be raised, the refusal is unrepairable (T4-DK). */
        RECORDED,
        /** A closure-refusal event, and the run is told that no work in it can lift the refusal. */
        UNANSWERABLE,
        /**
         * A closure-refusal event first; then its work item is raised, and when none can be, the run is told that no
         * work in it can lift the refusal (T4-EC, T6-U).
         */
        UNANSWERABLE_UNLESS_RAISED,
        /**
         * No closure-refusal event: the running artifact's refutation of a seed obligation (T4-DT) has only ever
         * been logged. Kept as it was in T4-MD step 3, a move; whether it should be recorded is open.
         */
        NOT_RECORDED
    }

    /**
     * Required subgoals block closure, and some can still be worked: they are reopened, once each.
     *
     * @param reopenings the subgoals to reopen and why
     * @param suiteMoved whether these are given-up subgoals the operator's suite moved past (T6-T), rather than
     *                   completed ones that contradict their own banked criteria (run 18)
     */
    record Reopen(List<Reopening> reopenings, boolean suiteMoved) implements ClosureVerdict {
        public Reopen {
            reopenings = List.copyOf(reopenings);
        }
    }

    /**
     * One subgoal to reopen.
     *
     * @param goalId the subgoal
     * @param reason the disposition's rationale
     * @param detail what the log says about it
     */
    record Reopening(String goalId, String reason, String detail) {}

    /** Required subgoals block closure and none can be reopened: the root is given up. */
    record GiveUp(String reason, List<String> blockers) implements ClosureVerdict {
        public GiveUp {
            blockers = List.copyOf(blockers);
        }
    }

    /** Every check passed, or one closed on the objective: the root completes, for this reason. */
    record Completion(String reason) implements ClosureVerdict {}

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
     * @param originatingGate the check that re-decides its fixes (T4-CC); null for none
     * @param claim           what the item claims of the artifact, for the observation that retires it (T4-DW);
     *                        null for none
     * @param intentCheck     whether the item was raised by the intent check, and closes only when it passes (T1-GV)
     */
    record Repair(String description, boolean gateObservation, List<String> criteria, String originatingGate,
                  String claim, boolean intentCheck) {
        public Repair {
            criteria = List.copyOf(criteria);
        }

        Repair(String description, boolean gateObservation, List<String> criteria, String originatingGate, String claim) {
            this(description, gateObservation, criteria, originatingGate, claim, false);
        }
    }
}
