package com.walpro.autobuilder.kernel.domain.policy;

import java.util.List;

public sealed interface PolicyDecision {

    record Allowed() implements PolicyDecision {}

    record Denied(
            List<String> reasons
    ) implements PolicyDecision {

        public Denied {
            reasons = List.copyOf(reasons);
        }
    }

    static PolicyDecision allow() {
        return new Allowed();
    }

    static PolicyDecision deny(String reason) {
        return new Denied(List.of(reason));
    }
}