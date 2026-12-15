package com.walpro.autobuilder.capability.api;

import java.time.Duration;

public record ResourceBudget(
        Duration maximumDuration,
        long maximumMemoryBytes,
        long maximumTokens
) {}