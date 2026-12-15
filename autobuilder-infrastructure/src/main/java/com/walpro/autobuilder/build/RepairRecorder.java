package com.walpro.autobuilder.build;

import com.walpro.autobuilder.run.build.BuildOutcome;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * Records what a staged repair changed and the build that verified it, as evidence beside the journal. T4-MN: owned by
 * the staged repairs, implemented by the merge observer.
 */
public interface RepairRecorder {

    void recordVerifiedTreeRepair(String rule, Map<String, String> baseline, Map<String, String> inputs,
                                  Map<String, String> writes, Set<String> deletions, BuildOutcome build) throws IOException;

    void recordVerifiedBuildRepair(String cycle, String rule, String path, String before, String after,
                                   Map<String, String> baseline, Map<String, String> inputs, String command) throws IOException;
}
