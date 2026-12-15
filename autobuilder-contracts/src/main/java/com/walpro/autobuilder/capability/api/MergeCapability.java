package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * A merger combines the admitted versions of one file into a single version. It proposes the combined content; the
 * host decides whether it is published, after its own checks, and records which contributions it carries.
 */
public interface MergeCapability extends Capability<MergeCapability.Request, MergeCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("6e3a9c51-2d84-4f17-b6a0-8c5d1e7f2b93"), new ContractVersion("1")),
            new ContractReference(ContractId.of("a4f81d26-93b7-4e5c-8a1f-0b6e2c9d7f58"), new ContractVersion("1")));

    /**
     * @param path     the file the versions are of
     * @param base     the file as it is now in the project; empty when it does not exist yet
     * @param versions the admitted versions to combine, in the order the host collected them
     * @param goal     the goal the versions were made for
     * @param evidence the same, with what the loop observed, as named sections of text in reading order
     * @param cycle    the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String path, String base, List<Version> versions, String goal, List<Section> evidence, String cycle) {
        public Request {
            versions = List.copyOf(versions);
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * One admitted version of the file.
     *
     * @param origin   the cycle that made it, as the run's logs name it
     * @param subgoals the work it was made for, as the goals describe it
     * @param score    its evaluation score; null when it has none
     */
    record Version(String content, String origin, List<String> subgoals, Double score) {
        public Version {
            subgoals = List.copyOf(subgoals);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    sealed interface Answer {
        /** The provider's own words, when it has any; a model's reply as it came. */
        String transcript();
    }

    /** The combined file, and why it is combined that way when the provider says. */
    record Merged(String content, String reasoning, String transcript) implements Answer {}

    /** The provider answered, but the answer cannot be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
