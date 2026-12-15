package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * An interpreter reads what a cycle did and advises the next one: a summary, directives for the agents, and requests
 * the loop may act on. It advises; the host decides how strongly and for how long a request holds, and whether it
 * holds at all.
 */
public interface InterpretationCapability
        extends Capability<InterpretationCapability.Request, InterpretationCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("9d2f6b18-3e7a-4c05-a1b9-7c4e8d30f5a2"), new ContractVersion("1")),
            new ContractReference(ContractId.of("2b7e4a95-81c3-4f6d-9e20-d5a1c6b83f47"), new ContractVersion("1")));

    /**
     * @param goal     the goal the cycle worked toward
     * @param evidence what the cycle did and what came before it, as named sections of text in reading order
     * @param cycle    the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String goal, List<Section> evidence, String cycle) {
        public Request {
            evidence = List.copyOf(evidence);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    /** What the interpreter may ask the loop to do next. */
    enum Proposal { REPLAN_REQUESTED, LOW_CONFIDENCE, DIVERGENCE_REQUEST }

    sealed interface Answer {
        /** The provider's own words, when it has any; a model's reply as it came. */
        String transcript();
    }

    /** The interpreter's reading of the cycle and what it proposes, in the order it gave them. */
    record Advice(String status, String summary, String directives, List<Proposal> proposals, String transcript)
            implements Answer {
        public Advice {
            proposals = List.copyOf(proposals);
        }
    }

    /** The provider answered, but the answer cannot be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
