package com.walpro.autobuilder.run.merge;

import java.util.Set;

public record MergeNode(
    String path,
    String mergedInCycle,
    Set<String> contributingCycles,
    String contentHash
) {}
