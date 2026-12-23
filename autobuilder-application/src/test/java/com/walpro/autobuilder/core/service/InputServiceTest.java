package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.checkpoint.CheckpointService;
import com.walpro.autobuilder.core.coldread.StatedInputService;
import com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker;
import com.walpro.autobuilder.core.merge.CapabilityImportService;
import com.walpro.autobuilder.core.merge.ProjectInputService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.CycleResultState;
import com.walpro.autobuilder.testsupport.Run;
import com.walpro.autobuilder.testsupport.RunBuilder;
import com.walpro.autobuilder.testsupport.Settings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * T4-MC step 7: the project's inputs as commands between cycles -- under the run lock, a point written afterwards, the
 * run resumed when an import is kept, cancelled or decided.
 */
class InputServiceTest {

    private final ProjectInputService projectInputs = mock(ProjectInputService.class);
    private final StatedInputService statedInputs = mock(StatedInputService.class);
    private final RootConvergenceTracker tracker = mock(RootConvergenceTracker.class);
    private final CheckpointService checkpoints = mock(CheckpointService.class);
    private final CapabilityImportService capabilityImports = mock(CapabilityImportService.class);
    private RunCoordinator run;
    private InputService inputs;

    @BeforeEach
    void setUp() {
        run = RunBuilder.run()
                .with(CheckpointService.class, checkpoints)
                .with(RootConvergenceTracker.class, tracker)
                .with(RunSettings.class, Settings.of(v -> v.commandWaitSeconds = 0))
                .build();
        inputs = new InputService(run, projectInputs, statedInputs, tracker,
                mock(com.walpro.autobuilder.goal.purpose.PurposeService.class), capabilityImports);
        ReflectionTestUtils.setField(run, "context", CycleContextData.builder().cycleName("cycle-7").build()
                .withPausedReason("import-pending").withCycleResultState(CycleResultState.GOAL_EXHAUSTED));
        ReflectionTestUtils.setField(run, "systemPaused", true);
    }

    @Test
    @DisplayName("a kept import resumes the run from the new state, tells the brake, and writes a point")
    void aKeptImportResumesTheRun() {
        inputs.keepInput("input-2", "operator");

        verify(projectInputs).keep("input-2", "operator");
        verify(tracker).inputArrived();
        CycleContextData after = run.getContext().orElseThrow();
        assertThat(after.pausedReason()).isNull();
        assertThat(after.cycleResultState()).isEqualTo(CycleResultState.CONTINUE);
        assertThat(run.isPaused()).isFalse();
        verify(checkpoints).writePoint(after, "an import was kept");
    }

    @Test
    @DisplayName("chosen capabilities come in as an import, and their selection records which one")
    void chosenCapabilitiesComeInAsAnImport() throws Exception {
        var request = mock(ProjectInputService.Request.class);
        var report = mock(ProjectInputService.Report.class);
        org.mockito.Mockito.when(capabilityImports.request("cap-1")).thenReturn(request);
        org.mockito.Mockito.when(projectInputs.bring(request)).thenReturn(report);
        org.mockito.Mockito.when(report.inputId()).thenReturn("input-3");

        assertThat(inputs.bringCapabilities("cap-1")).isSameAs(report);

        verify(capabilityImports).landed("cap-1", "input-3");
        verify(checkpoints).writePoint(run.getContext().orElseThrow(), "an input was brought in");
    }

    @Test
    @DisplayName("a reopened decision writes a point and leaves the pause as it was")
    void aReopenedDecisionDoesNotResume() throws Exception {
        inputs.reopenConflict("conflict-1", "operator");

        verify(projectInputs).reopen("conflict-1", "operator");
        assertThat(run.isPaused()).isTrue();
        verify(checkpoints).writePoint(any(), eq("a conflict decision was reopened"));
    }

    @Test
    @DisplayName("while a cycle holds the run lock, a command is refused and nothing is applied")
    void aCommandDuringACycleIsRefused() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread cycle = new Thread(() -> {
            Run.lockOf(run).lock();
            try {
                held.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                Run.lockOf(run).unlock();
            }
        });
        cycle.start();
        assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            assertThatThrownBy(() -> inputs.cancelInput("input-2", "operator"))
                    .isInstanceOf(RunCoordinator.CycleStillRunning.class);
            verify(projectInputs, never()).cancel(anyString(), anyString());
            verify(checkpoints, never()).writePoint(any(), anyString());
        } finally {
            release.countDown();
            cycle.join(5000);
        }
    }
}
