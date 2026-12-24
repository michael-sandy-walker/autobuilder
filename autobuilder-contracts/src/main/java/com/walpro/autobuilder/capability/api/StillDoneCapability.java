package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Says whether a project still does what a type did that is no longer in it. A closure rests on the answer, so one that
 * cannot be given must never read as done.
 */
public interface StillDoneCapability extends Capability<StillDoneCapability.Request, StillDoneCapability.Answer> {

    CapabilityContract CONTRACT = new CapabilityContract(
            new ContractReference(ContractId.of("21e355c5-ba5e-4346-a2b7-e5361359ac99"), new ContractVersion("1")),
            new ContractReference(ContractId.of("e9205eef-9f77-47c6-ba11-ab46d3e108bb"), new ContractVersion("1")));

    /**
     * @param type     the type that was to be used
     * @param intent   what the person asked for, in their words; null when it is not recorded
     * @param original the type's source as it was
     * @param code     the project's sources as they are now, by path
     * @param cycle    the loop cycle this request belongs to, as the run's logs name it
     */
    record Request(String type, String intent, String original, Map<String, String> code, String cycle) {
        public Request {
            code = Collections.unmodifiableMap(new LinkedHashMap<>(code));
        }
    }

    sealed interface Answer {}

    /**
     * @param done   whether the behaviour is there and reached when the project runs
     * @param where  the path of the one file that does it; null when it is not done, or none is named
     */
    record Judged(boolean done, String where, String reason) implements Answer {}

    /** No answer that can be used, and why. */
    record Unusable(String reason, String transcript) implements Answer {}
}
