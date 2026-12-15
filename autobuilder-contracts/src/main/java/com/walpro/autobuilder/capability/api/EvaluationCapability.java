package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * An evaluator assesses a candidate against the goal it was made for, from what the loop observed of it. It gives its
 * judgement; the host weighs it with its own checks and decides whether the candidate is accepted.
 */
public interface EvaluationCapability extends Capability<EvaluationCapability.Request, EvaluationCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("5a1c7e93-2f64-4b8d-b0e7-91d3c8a2f6b4"), new ContractVersion("1")),
            new ContractReference(ContractId.of("e8b3d0f2-6c19-4a75-8d4e-3f7a2b95c1d6"), new ContractVersion("1")));

    /**
     * @param goal     the goal the candidate was made for
     * @param criteria the criteria that say the goal is done, in the order the evidence numbers them
     * @param evidence the candidate and what the loop observed of it, as named sections of text in reading order
     * @param cycle    the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String goal, List<String> criteria, List<Section> evidence, String cycle) {
        public Request {
            criteria = List.copyOf(criteria);
            evidence = List.copyOf(evidence);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    /** Whether the evaluator would take the candidate. */
    enum Acceptance { ACCEPTED, REJECTED, NOT_EVALUATED }

    /** Where the goal stands with the candidate. */
    enum Progress { NOT_EVALUATED, PROGRESSING, STAGNATING, REGRESSING, FULFILLED, GIVEN_UP }

    sealed interface Answer {
        /** The provider's own words, when it has any; a model's reply as it came. */
        String transcript();
    }

    /**
     * @param score          from 0 to 1; null when the evaluator gave none
     * @param criteriaChecks one line per criterion it checked, as it wrote them
     */
    record Assessment(Double score, Acceptance acceptance, Progress progress, String message, String recommendation,
                      List<String> criteriaChecks, String transcript) implements Answer {
        public Assessment {
            criteriaChecks = List.copyOf(criteriaChecks);
        }
    }

    /** The provider answered, but the answer cannot be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
