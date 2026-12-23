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
 * A criteria judge says which of the asked criteria the given files meet. It judges only what it is shown; what a
 * verdict does to a goal, and which criteria a record answers without it, is the host's.
 */
public interface CriteriaJudgementCapability
        extends Capability<CriteriaJudgementCapability.Request, CriteriaJudgementCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("2f9a6c14-7d35-4e08-a1b6-c05e8d47f392"), new ContractVersion("1")),
            new ContractReference(ContractId.of("b47e0d83-19fc-4c62-8e7a-6d2193a5f0ce"), new ContractVersion("1")));

    /**
     * @param subject      what the files are to do, in its own words; may be empty
     * @param criteria     the criteria to judge
     * @param files        the files by path, all of them, in the order the host lists them; a judge that cannot take
     *                     them all at once chooses itself what it looks at for which criterion
     * @param observations what the loop observed of these files, as named sections of text in reading order
     * @param cycle        the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String subject, List<String> criteria, Map<String, String> files, List<Section> observations, String cycle) {
        public Request {
            criteria = List.copyOf(criteria);
            files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
            observations = List.copyOf(observations);
        }
    }

    /** One named part of what the loop observed. */
    record Section(String name, String text) {}

    /** A reason is what the judge gives for its verdict; empty when it gives none. */
    sealed interface Verdict {}

    /** The criterion holds, judged on every file it is about, each seen whole. */
    record Met(String reason) implements Verdict {}

    /** The files shown contradict the criterion or lack what it asks for; a part of them is enough to say so. */
    record NotMet(String reason) implements Verdict {}

    /** The criterion could not be settled, and why. */
    record NotJudged(String why) implements Verdict {}

    /** No reading of these files can settle it: it asks only for files that are not among them. */
    record OutsideTheFiles(List<String> asksFor) implements Verdict {
        public OutsideTheFiles {
            asksFor = List.copyOf(asksFor);
        }
    }

    sealed interface Answer {}

    /** @param verdicts one for each criterion asked, in the order asked */
    record Judged(List<Verdict> verdicts) implements Answer {
        public Judged {
            verdicts = List.copyOf(verdicts);
        }
    }

    /** The judge gave no answer that can be used, and why; it says nothing about the files. */
    record Unusable(String reason, String transcript) implements Answer {}
}
