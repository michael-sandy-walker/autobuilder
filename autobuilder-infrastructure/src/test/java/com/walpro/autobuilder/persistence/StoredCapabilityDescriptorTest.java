package com.walpro.autobuilder.persistence;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptorDigest;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.capability.CapabilityRegistered;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A capability registered before descriptors named their verification still reads, and its recorded digest holds. */
class StoredCapabilityDescriptorTest {

    /** From the journal of the run of 2026-12-22, event schema 2. */
    private static final String REGISTERED = """
            {"payloadType": "CapabilityRegistered",
             "capability": {"descriptor": {"reference": {"id": {"value": {"namespace": "autobuilder",
             "name": "evolution"}},
             "version": {"value": "e8ededf06395a44b"}},
             "description": "Autobuilder's evolution model",
             "provides": [{"namespace": "autobuilder",
             "name": "evolution",
             "schemaVersion": 1}],
             "requires": [],
             "contracts": [{"input": {"id": {"value": "3e396eaa-98bb-44af-9f8c-f2a8ca5ce19a"},
             "version": {"value": "2"}},
             "output": {"id": {"value": "75f8fd80-946f-4fa2-af27-26bf3f0b133b"},
             "version": {"value": "2"}}}],
             "permissions": [{"permission": {"namespace": "kernel",
             "operation": "propose-capability-mutation"},
             "resourceType": "project-artifact"}]},
             "implementation": {"id": {"value": "764c447e-0754-30c9-8618-9f8ad7a937a5"},
             "version": {"value": "e8ededf06395a44b1aa48bc0502ce2a45752d7c44d504d9d8efa742acd299b7e"}},
             "implementationDigest": {"algorithm": "sha256",
             "value": "e8ededf06395a44b1aa48bc0502ce2a45752d7c44d504d9d8efa742acd299b7e"},
             "descriptorDigest": {"algorithm": "sha256",
             "value": "9b08f188d25af20fbedf2995ecf723add924a49275e2bc791d67c6c8edc5bf51"},
             "registeredBy": {"value": "d39cced2-3f52-3d24-98ac-df925a0098b5"},
             "executor": {"value": "63a62477-d435-3b42-ae6c-9546bf08d987"},
             "status": "REGISTERED",
             "certification": null}}
            """;

    @Test
    void anOlderRegistrationReadsWithNoVerification_andKeepsItsDigest() throws Exception {
        var registered = ((CapabilityRegistered) KernelPersistenceJson.createMapper()
                .readValue(REGISTERED, DomainEvent.class)).capability();

        assertThat(registered.descriptor().verification()).isEmpty();
        assertThat(CapabilityDescriptorDigest.of(registered.descriptor())).isEqualTo(registered.descriptorDigest());
    }
}
