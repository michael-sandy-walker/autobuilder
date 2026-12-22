package com.walpro.autobuilder.kernel.domain.capability;

/** How a capability version is checked before it is certified. */
public enum VerificationProcedure {

    /** The project's recorded tasks are replayed on it, and its answers are judged beside the built-in's. */
    TASK_REPLAY,

    /** Tests of its contract pass in the build that installs it. */
    CONTRACT_TEST
}
