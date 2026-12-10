package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.capability.adapter.LegacyProjectKernel;
import com.walpro.autobuilder.client.LlmUsageTracker;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.AutobuilderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4-ML (plan slice 23): the status readout names the revision the project journal has committed, read from the
 * journal, so a readout whose cycle context trails the journal still says which state it is.
 */
class AutobuilderControllerStatusTest {

    private AutobuilderService service;
    private LegacyProjectKernel kernel;
    private AutobuilderController controller;

    @BeforeEach
    void setUp() {
        service = mock(AutobuilderService.class);
        kernel = mock(LegacyProjectKernel.class);
        // the status readout reads only the service and the journal; the other collaborators stay unset
        controller = new AutobuilderController(service, mock(LlmUsageTracker.class), kernel, mock(RunIdentityService.class),
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    @DisplayName("a context a cycle behind the journal still shows the journal's revision")
    void aTrailingContextShowsTheJournalsRevision() throws Exception {
        when(service.getContext()).thenReturn(Optional.of(CycleContextData.builder().cycleName("cycle-3").build()));
        when(kernel.committedRevision()).thenReturn(41L);

        var body = controller.status().getBody();

        assertThat(body.getCycleName()).isEqualTo("cycle-3");
        assertThat(body.getJournalRevision()).isEqualTo(41L);
    }

    @Test
    @DisplayName("before the first cycle the readout already names the journal's revision")
    void beforeTheFirstCycle() throws Exception {
        when(service.getContext()).thenReturn(Optional.empty());
        when(kernel.committedRevision()).thenReturn(7L);

        var body = controller.status().getBody();

        assertThat(body.getCycleName()).isNull();
        assertThat(body.getJournalRevision()).isEqualTo(7L);
    }

    @Test
    @DisplayName("an unreadable journal leaves the revision empty and the readout answering")
    void anUnreadableJournal() throws Exception {
        when(service.getContext()).thenReturn(Optional.empty());
        when(kernel.committedRevision()).thenThrow(new IOException("journal locked"));

        var response = controller.status();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getJournalRevision()).isNull();
    }
}
