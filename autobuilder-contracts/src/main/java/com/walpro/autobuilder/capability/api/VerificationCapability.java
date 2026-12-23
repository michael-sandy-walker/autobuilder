package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.List;

/**
 * A verifier measures whether a project's tree passes a check. It changes nothing in the sources it is given and
 * decides nothing: whether a failure is repaired, refuses a closure or rejects a candidate is the host's.
 * Version 2 adds the start check and what was seen.
 */
public interface VerificationCapability extends Capability<VerificationCapability.Request, VerificationCapability.Answer> {
    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("7c4d1e85-0b92-4a6f-93e1-5f8b2c7da410"), new ContractVersion("2")),
            new ContractReference(ContractId.of("d19a6b37-4e58-42c0-b7f5-08c3e6912a4d"), new ContractVersion("2")));

    /** What is asked of the tree. */
    enum Check {
        /** It builds into its artifact, and an artifact meant to be started can be. */
        PACKAGE,
        /** Its packaged artifact starts and does what the specification states; one built earlier is not judged. */
        START
    }

    /**
     * @param tree          the directory the project's files are in; build output may be written there, sources may not
     * @param cycle         the loop cycle this request belongs to, as the run's logs name it
     * @param specification what the project is to do, in its own words; empty when the check does not need it
     * @param criteria      the criteria to ask the running artifact, as the specification or the work states them
     * @param thorough      whether an answer may take minutes, as at the end of the work and not within a cycle
     */
    record Request(Check check, String tree, String cycle, String specification, List<String> criteria, boolean thorough) {
        public Request {
            criteria = criteria == null ? List.of() : List.copyOf(criteria);
        }

        public static Request packaging(String tree, String cycle) {
            return new Request(Check.PACKAGE, tree, cycle, "", List.of(), false);
        }
    }

    /**
     * What a started artifact was seen to do.
     *
     * @param serves          it started and answered everything the specification names as reachable
     * @param criteriaMet     the asked criteria seen to hold, in the words they were asked in
     * @param claimsMet       what was seen to hold, in the form the host compares claims in
     * @param criteriaRefuted the asked criteria seen not to hold; empty also when a failure is no single criterion's
     * @param askedMs         how long asking the criteria took, the start left out
     */
    record Observed(boolean serves, List<String> criteriaMet, List<String> claimsMet, List<String> criteriaRefuted,
                    long askedMs) {
        public static final Observed NOTHING = new Observed(false, List.of(), List.of(), List.of(), 0);

        public Observed {
            criteriaMet = List.copyOf(criteriaMet);
            claimsMet = List.copyOf(claimsMet);
            criteriaRefuted = List.copyOf(criteriaRefuted);
        }
    }

    sealed interface Answer {}

    record Passed(Observed seen) implements Answer {
        public Passed() {
            this(Observed.NOTHING);
        }
    }

    /**
     * @param reason what is wrong, in the words of the tool that found it where it has any. It says what was asked of
     *               the tree, and what that left out of what the specification writes: a failure of a simpler request
     *               reads as a failure of the stated one otherwise, and is looked for in the wrong place
     * @param files  the files the failure names, as the tool names them; empty when it names none
     * @param builds whether the tree itself built, so that what fails is its artifact
     * @param claim  which of the host's claims about the tree fails, where the verifier can tell; null otherwise
     */
    record Failed(String reason, List<String> files, boolean builds, String claim, Observed seen) implements Answer {
        public Failed {
            files = List.copyOf(files);
        }

        public Failed(String reason, List<String> files, boolean builds) {
            this(reason, files, builds, null, Observed.NOTHING);
        }
    }

    /** No answer could be had, which says nothing about the tree. */
    record NotMeasured(String why) implements Answer {}
}
