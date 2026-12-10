package com.walpro.autobuilder.run.merge;

public record MergeOutcome(
        boolean successful,
        String mergedContent,
        String reasoning // optional: "Merged logging and Swagger annotations, preserved error handling."
) {}
