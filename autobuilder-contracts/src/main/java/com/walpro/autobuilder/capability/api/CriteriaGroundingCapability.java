package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Says which criteria a specification states and which were added beyond it. What an added criterion may still do --
 * guide the work, but hold no closure -- is the host's.
 */
public interface CriteriaGroundingCapability
        extends Capability<CriteriaGroundingCapability.Request, CriteriaGroundingCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("1920cc16-bd9e-431c-8153-8989a5852d4c"), new ContractVersion("1")),
            new ContractReference(ContractId.of("a9fba2e7-f660-414f-8bff-8da78f9c9570"), new ContractVersion("1")));

    /** @param cycle the loop cycle or the work this request belongs to, as the run's logs name it */
    record Request(String specification, List<String> criteria, String cycle) {
        public Request {
            criteria = List.copyOf(criteria);
        }
    }

    enum Finding {
        /** The specification says it or directly implies it. */
        STATED,
        /** The specification neither says nor implies it. */
        ADDED,
        /** It could not be settled. */
        NOT_JUDGED
    }

    /**
     * @param reason    why, when the provider says so; empty otherwise
     * @param notStated the part of a stated criterion the specification does not give; empty when there is none, or when
     *                  the provider does not tell
     */
    record Verdict(Finding finding, String reason, String notStated) {}

    sealed interface Answer {}

    /** One verdict per criterion, in the order asked. */
    record Judged(List<Verdict> verdicts) implements Answer {
        public Judged {
            verdicts = List.copyOf(verdicts);
        }
    }

    /** No answer that can be used, and why; it says nothing about the criteria. */
    record Unusable(String reason, String transcript) implements Answer {}
}
