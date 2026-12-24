package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

/**
 * Says whether a test checks a claim as the claim is worded. The code is not in the request: a reading of the code would
 * answer whether the test fits the code.
 */
public interface TestReviewCapability extends Capability<TestReviewCapability.Request, TestReviewCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("1f8a281e-9619-48a0-8b72-c6f0be90336d"), new ContractVersion("1")),
            new ContractReference(ContractId.of("b32cfb22-fbf0-4ae5-a48b-85ec9d29ad9b"), new ContractVersion("1")));

    /**
     * @param specification what the project is asked for, where the claim comes from
     * @param test          the test's text
     * @param cycle         the loop cycle or the work this request belongs to, as the run's logs name it
     */
    record Request(String claim, String specification, String test, String cycle) {}

    sealed interface Answer {}

    /** @param reason what is missing or wrong, or why it passes; empty when the provider gives none */
    record Reviewed(boolean checksTheClaim, String reason) implements Answer {}

    /** No answer that can be used, and why; the host does not accept the test on it. */
    record Unusable(String reason, String transcript) implements Answer {}
}
