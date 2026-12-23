package com.walpro.autobuilder.port;

import com.walpro.autobuilder.run.build.BuildOutcome;

import java.time.Duration;

/** T4-MI: runs a build command in a tree and says how it ended; the process, its output and its timeout are its own. */
public interface BuildTool {

    /** False when builds are switched off; every run then answers {@code SKIPPED}. */
    boolean isEnabled();

    /**
     * Runs {@code command} in exactly {@code tree} ({@code null}: the configured compile command) and reports the
     * outcome; a run past its time limit, or whose caller is interrupted, is stopped with every process it started.
     */
    BuildOutcome executeIn(String tree, String cycleId, String command);

    /** The longest one run may take; past it the run is stopped. */
    Duration longestBuild();
}
