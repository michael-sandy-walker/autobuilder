package com.walpro.autobuilder.core.stuck;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.StuckObservation;
/**
 * T1-HD, run 2026-11-23_15-51-06 (edit-hunks-withheld, GOAL_FULFILLED 11/11): the saved ledger still listed three build
 * failures of rejected candidates as PENDING, and the end-of-run step filed a false ticket on it. The three signatures
 * below are the run's own, each seen three times as in the run.
 */
class StuckLedgerSavedAfterSuccessTest {

    private static final List<String> RUN_SIGNATURES = List.of(
            "the build fails: EditHunksTest.java: unclosed string literal",
            "the build fails: EditHunksTest.java: reached end of file while parsing",
            "the build fails: EditHunksTest.java: illegal start of expression");

    private static List<String> savedStatuses(Path root) throws Exception {
        JsonNode saved = new ObjectMapper().readTree(root.resolve(StuckLayer.LEDGER_PATH).toFile());
        List<String> out = new ArrayList<>();
        saved.forEach(e -> out.add(e.path("status").asText()));
        return out;
    }

    @Test
    void aSuccessfulBuildAfterTheFailures_savesTheirReturnToWatching(@TempDir Path root) throws Exception {
        StuckLayer layer = new StuckLayer();
        ReflectionTestUtils.setField(layer, "fileService", new FileService(root.toString(), new ObjectMapper()));
        for (String sig : RUN_SIGNATURES) {
            for (int i = 0; i < 3; i++) layer.report(StuckObservation.Source.BUILD, sig, List.of("line=+ \""));
        }
        assertThat(savedStatuses(root)).as("the run's state before the merged code built").contains("PENDING");

        layer.buildSucceeded("cycle-after");

        assertThat(savedStatuses(root)).as("saved, not only changed in memory: the saved ledger lists no entry that is "
                + "only being watched, so nothing is left in it").isEmpty();
        assertThat(layer.ledger().pending()).isEmpty();
    }
}
