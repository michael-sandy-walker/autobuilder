package com.walpro.autobuilder.kernel.decision;

import java.util.Map;

public record Violation(
        RejectionCode code,
        String message,
        Map<String, String> details
) {

    public Violation {
        details = Map.copyOf(details);
    }
}