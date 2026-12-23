package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A scope reviewer says whether a change belongs to the goal it was made for. It judges only that: how good the change is,
 * is the evaluator's, and what a change outside its goal means for the work, the host's.
 */
public interface ScopeReviewCapability extends Capability<ScopeReviewCapability.Request, ScopeReviewCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("91c5e7a2-3b08-4f6d-8d17-e2a94c60b5f8"), new ContractVersion("1")),
            new ContractReference(ContractId.of("4d83f21b-a67e-49c0-b5e9-0c71d8a3462f"), new ContractVersion("1")));

    /**
     * @param goal   the goal the change was made for, as the change itself names it
     * @param open   the goals still open, the change's own among them when it is; one of these may fit it better
     * @param closed the goals already done
     * @param cycle  the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(Goal goal, List<Goal> open, List<Goal> closed, Change change, String cycle) {
        public Request {
            open = List.copyOf(open);
            closed = List.copyOf(closed);
        }
    }

    /** @param id names the goal in the answer and means nothing else */
    record Goal(String id, String text) {}

    /**
     * @param files        the files the change adds or rewrites, by path, with their new content
     * @param deleted      the paths it removes
     * @param summary      what it changes, in a line
     * @param declarations the declarations it adds, changes or removes, as text
     */
    record Change(Map<String, String> files, List<String> deleted, String summary, String declarations) {
        public Change {
            files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
            deleted = List.copyOf(deleted);
        }
    }

    sealed interface Answer {}

    /** The change belongs to its goal. */
    record Within(String message) implements Answer {}

    /** Some of it does, or the reviewer cannot tell. */
    record Partly(String message) implements Answer {}

    /** @param betterGoal the open goal it fits instead, by its id; null when none does */
    record Outside(String message, String betterGoal) implements Answer {}

    /** The reviewer gave no answer that can be used, and why; it says nothing about the change. */
    record Unusable(String reason, String transcript) implements Answer {}
}
