package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A provider answers the selected goal with a candidate, from a read-only view of the project and what the loop
 * observed. Version 2 adds the evidence sections and the three kinds of answer.
 */
public interface CandidateCapability extends Capability<CandidateCapability.Request, CandidateCapability.Answer> {
    /**
     * The longest one {@link #execute} may take, as the provider states it; the host gives its attempt this long before
     * a proposal is refused. Two minutes unless the provider says otherwise.
     */
    default java.time.Duration longestInvocation() {
        return java.time.Duration.ofMinutes(2);
    }

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("3e396eaa-98bb-44af-9f8c-f2a8ca5ce19a"), new ContractVersion("2")),
            new ContractReference(ContractId.of("75f8fd80-946f-4fa2-af27-26bf3f0b133b"), new ContractVersion("2")));

    /**
     * @param files       the project's files as they are now, by path
     * @param evidence    what the loop observed, as named sections of text in the order a reader should take them
     * @param cycle       the loop cycle this request belongs to, as the run's logs name it
     * @param projectDirectory where the project's files are on disk, for reading only
     * @param retry       the last candidate for this work was rejected
     */
    record Request(String goal, List<String> criteria, Map<String, String> files, Set<String> writablePaths,
                   boolean divergent, List<Section> evidence, String cycle, String projectDirectory, boolean retry) {
        public Request {
            criteria = List.copyOf(criteria);
            files = Map.copyOf(files);
            writablePaths = Set.copyOf(writablePaths);
            evidence = List.copyOf(evidence);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    /** A file's new contents. */
    record Write(String path, String content) {}

    sealed interface Answer {
        /** The provider's own words, when it has any; a model's reply as it came. */
        String transcript();
    }

    /** Files to write and delete, in the order the provider gave them. */
    record Changes(List<Write> writes, List<String> deletes, String rationale, String transcript) implements Answer {
        public Changes {
            writes = List.copyOf(writes);
            deletes = List.copyOf(deletes);
        }
    }

    /** The work is already done; nothing needs to change. */
    record NothingToChange(String rationale, String transcript) implements Answer {}

    /** The provider answered, but the answer cannot be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
