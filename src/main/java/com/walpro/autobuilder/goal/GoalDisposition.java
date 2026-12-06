package com.walpro.autobuilder.goal;

/**
 * A planning decision about a goal that is not finding its criteria met. The journal adapter translates it into the
 * kernel's disposition, which decides the resulting status.
 */
public enum GoalDisposition {
    /** The goal's unmet criteria were divided into follow-up goals. */
    DELEGATED,
    /** The goal closed with its remaining criteria carried by follow-up goals. */
    GRADUATED,
    /** Other work covers the goal. */
    SUBSUMED,
    /** The goal is given up. */
    ABANDONED,
    /** A closed goal is open again. */
    REOPENED,
    /** An active goal restarts its evidence, as on resume. */
    REGROUNDED
}
