package com.walpro.autobuilder.kernel.decision;

/**
 * Represents the outcome of deciding a command against a snapshot.
 * {@link Accepted} carries proposed events and {@link Rejected} carries violations.
 */
public sealed interface KernelDecision
        permits Accepted, Rejected {

    default boolean isAccepted() {
        return this instanceof Accepted;
    }

    default boolean isRejected() {
        return this instanceof Rejected;
    }
}