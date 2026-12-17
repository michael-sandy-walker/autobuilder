package com.walpro.autobuilder.core.init;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.settings.AutobuilderConfigProperties;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.walpro.autobuilder.platform.RunIdentityService;
class SystemResetConfigTest {

    @TempDir
    Path tmp;

    private SystemResetConfig resetConfig;
    private RunIdentityService runIdentityService;

    @BeforeEach
    void setUp() throws IOException {
        FileService fileService = new FileService(tmp.toString(), new ObjectMapper());
        Files.createDirectories(tmp.resolve("bootstrap"));
        Files.writeString(tmp.resolve("bootstrap/seed.txt"), "seed goal");
        runIdentityService = new RunIdentityService(fileService, new ObjectMapper());
        resetConfig = new SystemResetConfig(
                mock(AutobuilderConfigProperties.class),
                fileService,
                mock(GoalPlannerService.class), org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalCommands.class),
                mock(CriteriaVerificationService.class),
                runIdentityService,
                new com.walpro.autobuilder.goal.GoalTransitionLog(fileService, new ObjectMapper().findAndRegisterModules()));
    }

    @Test
    void resetSystemForce_keepsTheSymbolImportCache_wipesTheRunState() throws IOException {
        // T4-CD slice 3 (reverses the T4-BM step-6a wipe): resolutions are ecosystem facts, not
        // run facts. The step-6 dependency-fingerprint keying makes staleness self-correcting —
        // entries only serve under their recorded dependency context — and the 6a pollution
        // classes are each closed by later mechanisms (member-token gate, BOM version omission,
        // discovery-first ordering). Run state (output/, meta/, snapshots, mutations) still wipes.
        Files.createDirectories(tmp.resolve("cache"));
        Files.writeString(tmp.resolve("cache/symbol-imports.json"), "{\"Loan\":null}");
        Files.createDirectories(tmp.resolve("output"));
        Files.writeString(tmp.resolve("output/App.java"), "class App {}");
        Files.createDirectories(tmp.resolve("meta"));
        Files.writeString(tmp.resolve("meta/run-end-report.json"), "{}");

        resetConfig.resetSystemForce();

        assertThat(tmp.resolve("cache/symbol-imports.json")).as("ecosystem knowledge survives").exists();
        assertThat(tmp.resolve("output/App.java")).doesNotExist();
        assertThat(tmp.resolve("meta/run-end-report.json")).as("a reset severs the lineage").doesNotExist();
        assertThat(tmp.resolve("output")).as("base folders recreated").exists();
    }

    @Test
    void resetSystemForce_keepsTheDecisionRecordAndItsReviews() throws IOException {
        Files.createDirectories(tmp.resolve("meta"));
        Files.writeString(tmp.resolve("meta/decisions.ndjson"), "{\"id\":\"2026-11-21_23-30-55#1\"}\n");
        Files.writeString(tmp.resolve("meta/decision-reviews.ndjson"), "{\"decision\":\"2026-11-21_23-30-55#1\"}\n");
        Files.writeString(tmp.resolve("meta/stuck-ledger.json"), "[]");

        resetConfig.resetSystemForce();

        assertThat(tmp.resolve("meta/decisions.ndjson")).as("history, not run state").hasContent("{\"id\":\"2026-11-21_23-30-55#1\"}");
        assertThat(tmp.resolve("meta/decision-reviews.ndjson")).exists();
        assertThat(tmp.resolve("meta/stuck-ledger.json")).doesNotExist();
    }

    @Test
    void resetSystemForce_renewsTheLineageIdentity() throws IOException {
        // T4-CJ: a reset severs the lineage — the pre-reset lineage id must not survive into
        // the new run, and the renewed id must be persisted for a future resume to inherit.
        String before = runIdentityService.lineageId();

        resetConfig.resetSystemForce();

        String after = runIdentityService.lineageId();
        assertThat(after).isNotEqualTo(before);
        assertThat(tmp.resolve("meta/run-identity.json")).exists();
        assertThat(Files.readString(tmp.resolve("meta/run-identity.json"))).contains(after);
    }
}
