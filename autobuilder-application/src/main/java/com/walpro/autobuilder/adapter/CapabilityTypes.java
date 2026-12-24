package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;

/** The types under which a capability says what it can stand in for. */
public final class CapabilityTypes {

    private CapabilityTypes() {
    }

    /** What a cycle uses under {@code name}: planner, evolution, evaluation, merge. */
    public static CapabilityType ofCycle(String name) {
        return new CapabilityType("autobuilder", name, 1);
    }
}
