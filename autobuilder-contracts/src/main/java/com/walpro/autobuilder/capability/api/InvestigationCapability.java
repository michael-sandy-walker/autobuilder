package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An investigator answers a question from logs and files it looks into itself. It only reads; whether its answer holds
 * and what it is used for is the host's.
 */
public interface InvestigationCapability extends Capability<InvestigationCapability.Request, InvestigationCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("c3e18f60-52ad-4b97-9f0e-7a6b14d28c95"), new ContractVersion("1")),
            new ContractReference(ContractId.of("08b7d4f9-e61c-4a23-87d5-f19c3a50be62"), new ContractVersion("1")));

    /**
     * @param logs      each log's lines by its name, oldest first
     * @param project   the folder of the project whose files may be read as they are now; null when there is none
     * @param probes    how many times it may look before it has to answer
     * @param objection an earlier answer to this question that did not hold, to go on from; null at first
     * @param cycle     the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String question, Map<String, List<String>> logs, String project, int probes, Objection objection,
                   String cycle) {
        public Request {
            logs = Collections.unmodifiableMap(new LinkedHashMap<>(logs));
        }
    }

    /** What does not hold in {@code earlier}, and where the sources say otherwise. */
    record Objection(Answered earlier, String text) {}

    /** One look into a source: what was asked of it and what it showed. */
    record Probe(String asked, String result) {}

    /** Lines of a source, the first counted as 1; the source is a log's name or a project file's path. */
    record Place(String source, int first, int last) {}

    /**
     * What the investigator did.
     *
     * @param probes     every look in order, over all the answers objected to
     * @param read       what it read from, so an answer can say where it came from; null when from nothing
     * @param probesLeft how many looks it did not use
     * @param transcript its own notes, to go on from after an objection; only another version of it can read them
     */
    record Work(List<Probe> probes, String read, int probesLeft, List<String> transcript) {
        public Work {
            probes = List.copyOf(probes);
            transcript = List.copyOf(transcript);
        }
    }

    sealed interface Answer {
        Work work();
    }

    /** @param places the lines the answer says it rests on, in its order; empty when it names none */
    record Answered(String text, List<Place> places, Work work) implements Answer {
        public Answered {
            places = List.copyOf(places);
        }
    }

    /** No answer came back, and why; it says nothing about the question. */
    record Unanswered(String why, Work work) implements Answer {}
}
