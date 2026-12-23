package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * A verifier measures whether a project's tree passes a check. It changes nothing in the sources it is given and
 * decides nothing: whether a failure is repaired, refuses a closure or rejects a candidate is the host's.
 */
public interface VerificationCapability extends Capability<VerificationCapability.Request, VerificationCapability.Answer> {
    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("7c4d1e85-0b92-4a6f-93e1-5f8b2c7da410"), new ContractVersion("1")),
            new ContractReference(ContractId.of("d19a6b37-4e58-42c0-b7f5-08c3e6912a4d"), new ContractVersion("1")));

    /** What is asked of the tree. */
    enum Check {
        /** It builds into its artifact, and an artifact meant to be started can be. */
        PACKAGE
    }

    /**
     * @param tree  the directory the project's files are in; build output may be written there, sources may not
     * @param cycle the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(Check check, String tree, String cycle) {}

    sealed interface Answer {}

    record Passed() implements Answer {}

    /**
     * @param reason what is wrong, in the words of the tool that found it where it has any
     * @param files  the files the failure names, as the tool names them; empty when it names none
     * @param builds whether the tree itself built, so that what fails is its artifact
     */
    record Failed(String reason, List<String> files, boolean builds) implements Answer {
        public Failed {
            files = List.copyOf(files);
        }
    }

    /** No answer could be had, which says nothing about the tree. */
    record NotMeasured(String why) implements Answer {}
}
