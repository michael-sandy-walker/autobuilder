package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.adapter.JournalCandidateCapabilities;
import com.walpro.autobuilder.adapter.ProviderJars;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T4-MO: the proposal endpoint's answers. */
class CapabilityControllerTest {

    private final JournalCandidateCapabilities capabilities = mock(JournalCandidateCapabilities.class);
    private final com.walpro.autobuilder.adapter.CapabilityCertifier certifier =
            mock(com.walpro.autobuilder.adapter.CapabilityCertifier.class);
    private final CapabilityController controller = new CapabilityController(capabilities, certifier);
    private final CapabilityReference reference =
            new CapabilityReference(new CapabilityId("fixture", "ledger-writer"), new CapabilityVersion("1"));

    @Test
    void aRegisteredProposalIsOk() throws IOException {
        when(capabilities.proposeJar("ledger.jar", "operator")).thenReturn(List.of(
                new JournalCandidateCapabilities.Proposal(reference, "ledger.jar", "d1", Optional.of("abc1234"), Optional.empty())));

        var reply = controller.propose("ledger.jar", "operator");

        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        assertThat((List<Map<String, Object>>) reply.getBody().get("proposals")).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("capability", "fixture:ledger-writer@1").containsEntry("registered", true)
                    .containsEntry("sourceRevision", "abc1234");
        });
    }

    @Test
    void aRefusedProposalSaysWhy() throws IOException {
        when(capabilities.proposeJar("host.jar", "operator")).thenReturn(List.of(new JournalCandidateCapabilities.Proposal(
                reference, "host.jar", "d2", Optional.empty(), Optional.of("the namespace autobuilder is the host's own"))));
        when(capabilities.proposeJar("missing.jar", "operator")).thenThrow(new IOException("No jar named missing.jar"));

        var refused = controller.propose("host.jar", "operator");
        assertThat(refused.getStatusCode().value()).isEqualTo(400);
        assertThat(refused.getBody().toString()).contains("the namespace autobuilder is the host's own");
        assertThat(controller.propose("missing.jar", "operator").getBody()).containsEntry("message", "No jar named missing.jar");
    }

    @Test
    void theListingShowsTheFolderAndTheRegisteredProviders() throws IOException {
        when(capabilities.jars()).thenReturn(ProviderJars.none());
        when(capabilities.registeredCapabilities()).thenReturn(List.of());

        var body = controller.list().getBody();

        assertThat(body).containsKeys("directory", "jars", "registered", "certification");
    }

    @Test
    void theOperatorsDecisionsSayWhatHappenedOrWhyNot() throws IOException {
        when(capabilities.promote(reference, "ready")).thenReturn(Optional.empty());
        when(capabilities.rollBackTo(reference, "back")).thenReturn(Optional.of("not possible while the version is REVOKED"));

        assertThat(controller.promote("fixture:ledger-writer@1", "ready").getBody())
                .containsEntry("ok", true).containsEntry("message", "promoted fixture:ledger-writer@1");
        var refused = controller.rollBack("fixture:ledger-writer@1", "back");
        assertThat(refused.getStatusCode().value()).isEqualTo(400);
        assertThat(refused.getBody()).containsEntry("refusedBecause", "not possible while the version is REVOKED");
        assertThat(controller.withdraw("nonsense", "x").getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void aCertificationIsStartedOncePerCapabilityAtATime() {
        when(certifier.start(reference, 5)).thenReturn(true, false);

        assertThat(controller.certify("fixture:ledger-writer@1", 5).getStatusCode().value()).isEqualTo(202);
        assertThat(controller.certify("fixture:ledger-writer@1", 5).getStatusCode().value()).isEqualTo(409);
        assertThat(controller.certify("not a name", 5).getStatusCode().value()).isEqualTo(400);
    }
}
