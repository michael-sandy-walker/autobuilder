package com.walpro.autobuilder.build;

import com.walpro.autobuilder.run.StuckObservation;

import java.util.List;
import java.util.Map;

/**
 * What the build gates tell the stuck layer: a defect seen again, a build or a suite that passed, the change made for a
 * signature. T4-MN: an interface the gates own, which {@code StuckLayer} implements, so the gates do not depend on the
 * layer that judges what they saw.
 */
public interface StuckReporter {

    /** One observation from a detector. */
    void report(StuckObservation.Source source, String signature, List<String> detail);

    /** The merged code built in this cycle. */
    void buildSucceeded(String cycleId);

    /** The suite passed in this cycle. */
    void testsPassed(String cycleId);

    /** The files changed in answer to a signature, kept to tell a repeated attempt from a new one. */
    void rememberChange(String signature, Map<String, String> files);
}
