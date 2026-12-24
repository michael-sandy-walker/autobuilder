package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * Says which fact would let a failure that keeps returning be mended, and which commands show it. It runs nothing and
 * sees no output: the host runs the commands it allows, in a copy nobody can write to, and what they print is the answer.
 */
public interface DiagnosisCapability extends Capability<DiagnosisCapability.Request, DiagnosisCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("277c68a7-ca9c-46b8-a5c4-6ef54c4a5dcb"), new ContractVersion("1")),
            new ContractReference(ContractId.of("6b3d8780-3b77-43ee-af61-61c876aef200"), new ContractVersion("1")));

    /**
     * @param failure        the failure, as the loop names it
     * @param compilerOutput what the compiler said, in its own words; empty when it said nothing
     * @param files          every file of the copy; those under {@code candidate/} are the change that failed
     * @param programs       the programs a command may name; there is no shell
     * @param commands       how many commands will be run at most
     * @param cycle          the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String failure, String compilerOutput, List<String> files, List<String> programs, int commands,
                   String cycle) {
        public Request {
            files = List.copyOf(files);
            programs = List.copyOf(programs);
        }
    }

    sealed interface Answer {
        /** The provider's own words, for the record. */
        String transcript();
    }

    /**
     * @param question the fact looked for; null when the provider names none
     * @param commands each a program and its arguments, paths relative to the copy
     */
    record Proposed(String question, List<List<String>> commands, String transcript) implements Answer {
        public Proposed {
            commands = commands.stream().map(List::copyOf).toList();
        }
    }

    /** No answer that can be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
