package com.walpro.autobuilder.protocol.build;

import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.merge.RolledBackReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.build.BuildErrorKind;
/** T1-DX: tests for the shared {@link RolledBackPromptBlock} formatter. */
class RolledBackPromptBlockTest {

    @Test
    void render_nullCtx_returnsNull() {
        assertThat(RolledBackPromptBlock.render(null)).isNull();
    }

    @Test
    void render_noObservation_returnsNull() {
        CycleContextData ctx = CycleContextData.builder().cycleName("c").build();
        assertThat(RolledBackPromptBlock.render(ctx)).isNull();
    }

    @Test
    void render_observationPresent_emitsRolledBackBlock() {
        RolledBackReport observation = new RolledBackReport(
                "cycle-rb",
                List.of("src/main/java/Foo.java", "src/main/java/Bar.java"),
                "cannot find symbol: Foo",
                BuildErrorKind.CANNOT_FIND_SYMBOL);
        CycleContextData ctx = CycleContextData.builder().cycleName("c").lastRollback(observation).build();

        String block = RolledBackPromptBlock.render(ctx);

        assertThat(block).isNotNull();
        assertThat(block)
                .contains("--- LAST CYCLE ROLLED BACK ---")
                .contains("Previous cycle: cycle-rb")
                .contains("CANNOT_FIND_SYMBOL")
                .contains("cannot find symbol: Foo")
                .contains("Restored paths (2)")
                .contains("- src/main/java/Foo.java")
                .contains("- src/main/java/Bar.java")
                .contains("structurally different approach");
    }

    @Test
    void render_emptyRestoredPaths_stillRendersHeaderAndCount() {
        RolledBackReport observation = new RolledBackReport(
                "cycle-rb", List.of(), "no POM in this directory", BuildErrorKind.MISSING_POM);
        CycleContextData ctx = CycleContextData.builder().cycleName("c").lastRollback(observation).build();

        String block = RolledBackPromptBlock.render(ctx);

        assertThat(block).isNotNull();
        assertThat(block).contains("Restored paths (0)").contains("MISSING_POM");
    }
}
