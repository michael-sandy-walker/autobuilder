package com.walpro.autobuilder.kernel.decision;

public sealed interface KernelDecision
        permits Accepted, Rejected {

    default boolean isAccepted() {
        return this instanceof Accepted;
    }

    default boolean isRejected() {
        return this instanceof Rejected;
    }
}