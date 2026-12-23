package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Says which of several work items, if any, is the one asked about. What follows from a match -- that two goals become
 * one, that a goal gets another parent -- is the host's.
 */
public interface GoalEquivalenceCapability
        extends Capability<GoalEquivalenceCapability.Request, GoalEquivalenceCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("6e20b8d1-94c7-4f3a-a5e2-3b7f61c09d84"), new ContractVersion("1")),
            new ContractReference(ContractId.of("f51a7c36-08de-4b92-96c4-d2e85f4b017a"), new ContractVersion("1")));

    /** What the item and its match have to be to each other. */
    enum Relation {
        /** Finishing one makes the other redundant; a part of the other, or a step towards it, is not the same work. */
        SAME_WORK,
        /** The same work, or a direct part of the match. */
        BELONGS_TO
    }

    /**
     * @param item    the work item asked about
     * @param others  the ones it is compared with, likeliest first
     * @param purpose what both projects are for, when {@code item} and {@code others} come from two; null within one plan
     * @param cycle   the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(Item item, List<Item> others, Relation relation, String purpose, String cycle) {
        public Request {
            others = List.copyOf(others);
        }
    }

    /** @param id names the item in the answer and means nothing else */
    record Item(String id, String text, List<String> criteria) {
        public Item {
            criteria = List.copyOf(criteria);
        }
    }

    sealed interface Answer {}

    /** @param reason why, when the provider gives one; empty otherwise */
    record Match(String id, String reason) implements Answer {}

    /** None of them is. */
    record NoMatch(String reason) implements Answer {}

    /** No answer that can be used, and why; the host treats it as no match. */
    record Unusable(String reason, String transcript) implements Answer {}
}
