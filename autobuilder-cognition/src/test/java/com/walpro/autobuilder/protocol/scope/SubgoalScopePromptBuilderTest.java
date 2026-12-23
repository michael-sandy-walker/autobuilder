package com.walpro.autobuilder.protocol.scope;

import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Change;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Goal;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Outside;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Partly;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Request;
import com.walpro.autobuilder.capability.api.ScopeReviewCapability.Within;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SubgoalScopePromptBuilderTest {

    @Test
    void thePromptNamesTheFilesAndDeclarationsAndTheGoalsWithTheirIds_neverTheFilesContent() {
        String prompt = SubgoalScopePromptBuilder.buildUserPrompt(request(
                new Change(Map.of("src/BookController.java", "/* 200 lines */"), List.of("src/Old.java"), "1 file", "+ createBook")));

        assertThat(prompt).contains("Id: goal-1\nText: Implement POST /books", "- goal-2: Implement GET /books",
                "NO_OP: false", "ChangedFiles: src/BookController.java", "DeletedPaths: src/Old.java",
                "--- STRUCTURAL DIFF (changed declarations) ---\n+ createBook").doesNotContain("200 lines");
    }

    /** The system prompt's NO_OP rule reads this line. */
    @Test
    void aChangeOfNothingSaysSo() {
        assertThat(SubgoalScopePromptBuilder.buildUserPrompt(request(new Change(Map.of(), List.of(), "", ""))))
                .contains("NO_OP: true", "ChangedFiles: (none)");
    }

    @Test
    void theModelsNumberOnlyTellsOutsideFromPartly() {
        var parser = new SubgoalScopeResponseParser();
        assertThat(parser.parse(reply("OUT_OF_SCOPE", "0.95", "goal-2"))).isEqualTo(new Outside("why", "goal-2"));
        assertThat(parser.parse(reply("OUT_OF_SCOPE", "0.95", "(none)"))).isEqualTo(new Outside("why", null));
        assertThat(parser.parse(reply("OUT_OF_SCOPE", "0.79", "goal-2"))).isEqualTo(new Partly("why"));
        assertThat(parser.parse(reply("PARTIAL", "0.95", "(none)"))).isEqualTo(new Partly("why"));
        assertThat(parser.parse(reply("IN_SCOPE", "0.20", "(none)"))).isEqualTo(new Within("why"));
        assertThat(parser.parse("I would say it fits.")).isNull();
    }

    private static String reply(String fit, String confidence, String best) {
        return "Fit: " + fit + "\nConfidence: " + confidence + "\nMessage: why\nBestMatchingSubGoalId: " + best;
    }

    private static Request request(Change change) {
        return new Request(new Goal("goal-1", "Implement POST /books"), List.of(new Goal("goal-2", "Implement GET /books")),
                List.of(), change, "cycle-1");
    }
}
