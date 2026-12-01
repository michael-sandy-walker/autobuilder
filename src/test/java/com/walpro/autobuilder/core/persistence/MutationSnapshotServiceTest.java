package com.walpro.autobuilder.core.persistence;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.ChangeExecution;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MutationSnapshotServiceTest {

    @Mock FileService fileService;
    @Mock ObjectMapper objectMapper;
    @Mock BehaviourLogger behaviourLogger;

    MutationSnapshotService service;

    @BeforeEach
    void setUp() {
        service = new MutationSnapshotService(fileService, objectMapper);
    }

    // --- persistMutationState ------------------------------------------------

    @Test
    void persistMutationState_noOp_whenMutationStateNull() throws Exception {
        CycleContextData ctx = CycleContextData.builder().cycleName("c").build();
        service.persistMutationState(ctx, null);
        verifyNoInteractions(fileService);
    }

    @Test
    void persistMutationState_noOp_whenNoEvolutionAndNoMutationPath() throws Exception {
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("c")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionRanThisCycle(false)
                .build();
        service.persistMutationState(ctx, null);
        verifyNoInteractions(fileService);
    }

    @Test
    void persistMutationState_updatesExistingMeta_withMutationState() throws Exception {
        // Normal path: meta.json exists → read it, update mutationState, write back.
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-16")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionRanThisCycle(true)
                .build();

        Path metaPath = Path.of("/abs/mutations/cycle-16/meta.json");
        when(fileService.resolveSecurePath("mutations/cycle-16/meta.json")).thenReturn(metaPath);
        when(fileService.existsResolved(metaPath)).thenReturn(true);

        String existingJson = "{}";
        when(fileService.readStringResolved(metaPath)).thenReturn(existingJson);
        CycleContextData existingMeta = CycleContextData.builder()
                .cycleName("cycle-16")
                .currentSubGoalId("goal-X")
                .build();
        when(objectMapper.readValue(existingJson, CycleContextData.class)).thenReturn(existingMeta);

        service.persistMutationState(ctx, null);

        ArgumentCaptor<Object> written = ArgumentCaptor.forClass(Object.class);
        verify(fileService).writeJson(eq("mutations/cycle-16/meta.json"), written.capture());
        CycleContextData saved = (CycleContextData) written.getValue();
        assertThat(saved.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(saved.currentSubGoalId()).isEqualTo("goal-X");
    }

    @Test
    void evaluationIsPersistedOnlyForTheProposalInTheSnapshot() throws Exception {
        var proposed = new ChangeExecution.Proposal("proposal-replacement", null, "goal", "same-fingerprint");
        var existing = CycleContextData.builder().cycleName("cycle").changeProposal(proposed).build();
        var evaluation = new ChangeExecution.Evaluation("proposal-old", ChangeExecution.Verdict.ACCEPTED, 0.8);
        var context = existing.withMutationPath("mutations/cycle").withMutationState(MutationAcceptanceState.ACCEPTED);
        var path = Path.of("/abs/mutations/cycle/meta.json");
        when(fileService.resolveSecurePath("mutations/cycle/meta.json")).thenReturn(path);
        when(fileService.existsResolved(path)).thenReturn(true);
        when(fileService.readStringResolved(path)).thenReturn("{}");
        when(objectMapper.readValue("{}", CycleContextData.class)).thenReturn(existing);

        service.persistMutationState(context.withChangeEvaluation(evaluation), null);
        verify(fileService, never()).writeJson(anyString(), any());

        var matched = context.recordChangeEvaluation(0.8);
        service.persistMutationState(matched, null);
        var saved = ArgumentCaptor.forClass(CycleContextData.class);
        verify(fileService).writeJson(eq("mutations/cycle/meta.json"), saved.capture());
        assertThat(saved.getValue().changeEvaluation()).isEqualTo(matched.changeEvaluation());
        assertThat(saved.getValue().changeEvaluation().authorizes(proposed)).isTrue();
    }

    @Test
    void persistMutationState_fallbackCreate_whenMetaMissing_cycle2Scenario() throws Exception {
        // T1-ED regression (cycle-2): meta.json doesn't exist when persistMutationState fires.
        // evolutionRanThisCycle=true means "wrote files" (T2-DH), so a fallback create is safe.
        // Must create meta.json from the current context with mutationState=ACCEPTED and emit a
        // behaviour event rather than swallowing the IOException silently.
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-2")
                .currentSubGoalId("goal-ce1310f7")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionRanThisCycle(true)
                .build();

        Path metaPath = Path.of("/abs/mutations/cycle-2/meta.json");
        when(fileService.resolveSecurePath("mutations/cycle-2/meta.json")).thenReturn(metaPath);
        when(fileService.existsResolved(metaPath)).thenReturn(false);

        service.persistMutationState(ctx, behaviourLogger);

        // fallback write: writeJson must be called with the current context
        ArgumentCaptor<Object> written = ArgumentCaptor.forClass(Object.class);
        verify(fileService).writeJson(eq("mutations/cycle-2/meta.json"), written.capture());
        CycleContextData saved = (CycleContextData) written.getValue();
        assertThat(saved.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(saved.cycleName()).isEqualTo("cycle-2");

        // behaviour event must be emitted so the operator can see this in behaviour-*.ndjson
        verify(behaviourLogger).mutationMetaPersistFailed(eq("cycle-2"),
                eq("mutations/cycle-2/meta.json"), contains("not_found_fallback_created"));
    }

    @Test
    void persistMutationState_silentForCrossCycleCarryoverMissing() throws Exception {
        // T1-CX: when evolution did NOT run this cycle and the carried-over mutationPath points
        // to a meta.json that no longer exists, the failure should be silent (debug only).
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-5")
                .mutationPath("mutations/cycle-3")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionRanThisCycle(false)
                .build();

        Path metaPath = Path.of("/abs/mutations/cycle-3/meta.json");
        when(fileService.resolveSecurePath("mutations/cycle-3/meta.json")).thenReturn(metaPath);
        when(fileService.existsResolved(metaPath)).thenReturn(false);

        service.persistMutationState(ctx, behaviourLogger);

        // no write, no behaviour event
        verify(fileService, never()).writeJson(any(), any());
        verifyNoInteractions(behaviourLogger);
    }

    // --- JSON round-trip regression -----------------------------------------

    @Test
    void cycleContextData_roundTrips_withLastRollbackPointPopulated() throws Exception {
        // T1-ED regression (2026-05-14 21:58 run): MergeRollbackPoint.isEmpty() was serialised
        // by Jackson as an "empty" JSON field because Jackson treats isXxx() as a JavaBean getter.
        // On deserialisation the 3-component record rejected it (UnrecognizedPropertyException),
        // which our persistMutationState fallback caught as IOException → wrote another corrupt
        // meta.json → infinite cascade. T1-EC sets ctx.lastRollbackPoint on every probe, so any
        // meta.json write after the probe runs hits this path.
        // Strict mode: any extraneous field produced by serialisation will trip deserialisation.
        // Validates that no isXxx() bean-getter (e.g. MergeRollbackPoint.isEmpty) leaks into JSON.
        ObjectMapper realMapper = new ObjectMapper().findAndRegisterModules()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

        Map<String, String> originals = new LinkedHashMap<>();
        originals.put("src/Main.java", "class Main {}");
        Set<String> newlyAdded = new LinkedHashSet<>();
        newlyAdded.add("src/NewFile.java");
        MergeRollbackPoint rollbackPoint = new MergeRollbackPoint(
                "cycle-2-probe", originals, newlyAdded);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-2")
                .outputPath("output")
                .currentSubGoalId("goal-ce1310f7")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionRanThisCycle(true)
                .lastRollbackPoint(rollbackPoint)
                .build();

        String json = realMapper.writeValueAsString(ctx);
        CycleContextData roundTripped = realMapper.readValue(json, CycleContextData.class);

        assertThat(roundTripped.cycleName()).isEqualTo("cycle-2");
        assertThat(roundTripped.mutationState()).isEqualTo(MutationAcceptanceState.ACCEPTED);
        assertThat(roundTripped.lastRollbackPoint()).isNotNull();
        assertThat(roundTripped.lastRollbackPoint().cycleId()).isEqualTo("cycle-2-probe");
        assertThat(roundTripped.lastRollbackPoint().originalContents()).containsEntry("src/Main.java", "class Main {}");
        assertThat(roundTripped.lastRollbackPoint().newlyAddedPaths()).contains("src/NewFile.java");
    }
}
