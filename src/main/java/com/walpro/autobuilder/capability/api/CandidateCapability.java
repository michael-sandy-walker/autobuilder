package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** A provider returns a candidate for the selected goal using a read-only project snapshot. */
public interface CandidateCapability extends Capability<CandidateCapability.Request, CandidateCapability.Changes> {
    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("3e396eaa-98bb-44af-9f8c-f2a8ca5ce19a"), new ContractVersion("1")),
            new ContractReference(ContractId.of("75f8fd80-946f-4fa2-af27-26bf3f0b133b"), new ContractVersion("1")));

    record Request(String goal, List<String> criteria, Map<String, String> publishedFiles,
                   Set<String> writablePaths, boolean divergent) {
        public Request {
            criteria = List.copyOf(criteria);
            publishedFiles = Map.copyOf(publishedFiles);
            writablePaths = Set.copyOf(writablePaths);
        }
    }

    record Changes(Map<String, String> writes, Set<String> deletes, String rationale) {
        public Changes {
            writes = Map.copyOf(writes);
            deletes = Set.copyOf(deletes);
        }
    }
}
