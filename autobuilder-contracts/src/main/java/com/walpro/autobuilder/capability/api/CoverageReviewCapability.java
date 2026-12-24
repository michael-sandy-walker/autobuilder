package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Says which features a specification asks for that no work item ever took up. Whether they become work is the host's.
 */
public interface CoverageReviewCapability extends Capability<CoverageReviewCapability.Request, CoverageReviewCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("dd8a5a0d-2115-4305-b5c9-7fe0d1734a9f"), new ContractVersion("1")),
            new ContractReference(ContractId.of("591a8101-58ca-4718-bcec-cd5e7db5e5c0"), new ContractVersion("1")));

    /**
     * @param attempted the work items that ended, done or given up, in the order they were made
     * @param cycle     the loop cycle or the work this request belongs to, as the run's logs name it
     */
    record Request(String specification, List<Attempted> attempted, String cycle) {
        public Request {
            attempted = List.copyOf(attempted);
        }
    }

    /** @param completed whether it was done; otherwise it was given up */
    record Attempted(String text, boolean completed) {}

    sealed interface Answer {}

    /** @param missing each feature no work item took up, in the specification's terms; empty when there is none */
    record Reviewed(List<String> missing) implements Answer {
        public Reviewed {
            missing = List.copyOf(missing);
        }
    }

    /** No answer that can be used, and why; it says nothing about what is covered. */
    record Unusable(String reason, String transcript) implements Answer {}
}
