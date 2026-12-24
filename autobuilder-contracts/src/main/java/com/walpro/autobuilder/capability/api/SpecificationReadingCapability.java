package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Splits a specification into its single obligations and says how each can be answered. What is written down of it, and
 * what closure asks, is the host's; the person may correct it.
 */
public interface SpecificationReadingCapability
        extends Capability<SpecificationReadingCapability.Request, SpecificationReadingCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("0754f861-7932-4cda-a8d0-ed539c8c815b"), new ContractVersion("1")),
            new ContractReference(ContractId.of("7b66ce37-5b5a-4943-ad14-4c6ac924a75a"), new ContractVersion("1")));

    /**
     * @param leftOut what an earlier reading left out of the specification's objective and this one has to carry; empty
     *                at first
     * @param cycle   the loop cycle or the work this request belongs to, as the run's logs name it
     */
    record Request(String specification, List<String> leftOut, String cycle) {
        public Request {
            leftOut = List.copyOf(leftOut);
        }
    }

    enum Kind {
        /** The finished result can be examined for it; also when it is unsure. */
        CHECK,
        /** It says how the work is done, which no finished result shows. */
        RULE,
        /** It says that the project's own tests pass. */
        TESTS_PASS
    }

    /** @param text one claim that stands alone, in the specification's words; may be empty for {@link Kind#TESTS_PASS} */
    record Obligation(Kind kind, String text) {}

    sealed interface Answer {}

    /** The obligations in the specification's order. */
    record Read(List<Obligation> obligations) implements Answer {
        public Read {
            obligations = List.copyOf(obligations);
        }
    }

    /** No answer that can be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
