package com.walpro.autobuilder.kernel.decision;

import java.util.List;
import java.util.Map;

public record Rejected(
        List<Violation> violations
) implements KernelDecision {

    public Rejected {
        violations = List.copyOf(violations);

        if (violations.isEmpty()) {
            throw new IllegalArgumentException(
                    "A rejection must contain a violation"
            );
        }
    }

    public static Rejected of(RejectionCode code) {
        return new Rejected(List.of(
                new Violation(
                        code,
                        code.name(),
                        Map.of()
                )
        ));
    }

    public static Rejected of(
            RejectionCode code,
            String message
    ) {
        return new Rejected(List.of(
                new Violation(code, message, Map.of())
        ));
    }

    public RejectionCode code() {
        return violations.getFirst().code();
    }
}