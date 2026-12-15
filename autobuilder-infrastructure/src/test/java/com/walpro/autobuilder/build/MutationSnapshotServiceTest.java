package com.walpro.autobuilder.build;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.merge.MergeRollbackPoint;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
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

    // --- JSON round-trip regression -----------------------------------------

    @Test
    void cycleContextData_roundTrips_withLastRollbackPointPopulated() throws Exception {
        // T1-ED regression (2026-05-14 21:58 run): MergeRollbackPoint.isEmpty() was serialised
        // by Jackson as an "empty" JSON field because Jackson treats isXxx() as a JavaBean getter.
        // On deserialisation the 3-component record rejected it (UnrecognizedPropertyException),
        // which the (since removed) meta.json state writer caught as IOException → wrote another corrupt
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
