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
 * Writes the change a specification asks for as a throwaway, for tests written from the same words to be checked on.
 * The request has no place for one of those tests: an implementation written towards a test says nothing about it.
 */
public interface TrialImplementationCapability
        extends Capability<TrialImplementationCapability.Request, TrialImplementationCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("fd4545fc-b9cf-488e-97b2-3d01d6df0c71"), new ContractVersion("1")),
            new ContractReference(ContractId.of("c0609a1d-7da0-4cad-865e-53cc9021ab3c"), new ContractVersion("1")));

    /**
     * @param specification what the project is asked for
     * @param sources       the project's sources as they are now, by path
     * @param tests         the tests the project has, by path
     * @param missed        claims about the change that earlier implementations did not meet; empty when none is known
     * @param objection     what is wrong with an earlier answer to this request, to go on from; null at first
     * @param cycle         the loop cycle or the work this request belongs to, as the run's logs name it
     */
    record Request(String specification, Map<String, String> sources, Map<String, String> tests, List<String> missed,
                   Objection objection, String cycle) {
        public Request {
            sources = Collections.unmodifiableMap(new LinkedHashMap<>(sources));
            tests = Collections.unmodifiableMap(new LinkedHashMap<>(tests));
            missed = List.copyOf(missed);
        }

        public Request after(Answer earlier, Finding finding, String said) {
            return new Request(specification, sources, tests, missed, new Objection(earlier, finding, said), cycle);
        }
    }

    /** @param said the compiler's or the test runner's words, never a test's text; empty when there are none */
    record Objection(Answer earlier, Finding finding, String said) {}

    enum Finding { CHANGES_NO_SOURCE, DOES_NOT_COMPILE, CLAIMS_NOT_MET }

    sealed interface Answer {
        /** The provider's own words, to go on from after an objection; only another version of it can read them. */
        String transcript();
    }

    /** @param files the full new content of every source file added or changed, by its path from the project's root */
    record Change(Map<String, String> files, String transcript) implements Answer {
        public Change {
            files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
        }
    }

    /** No change came back, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
