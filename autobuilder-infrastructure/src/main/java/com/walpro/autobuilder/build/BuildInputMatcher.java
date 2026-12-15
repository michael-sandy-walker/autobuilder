package com.walpro.autobuilder.build;

import com.walpro.autobuilder.run.CycleContextData;

import java.util.UUID;

/**
 * Names the recorded candidate a probe build is about to compile, when the staged bytes are that candidate's. T4-MN:
 * owned by the compile probe, implemented by the evaluation observer.
 */
public interface BuildInputMatcher {

    /** The candidate's id, or null when the staged input is not a recorded candidate. */
    UUID matchBuildInput(CycleContextData context);
}
