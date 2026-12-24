package com.walpro.autobuilder.analysis.coverage;

import com.walpro.autobuilder.capability.api.CoverageReviewCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class CoverageRetrospectiveServiceTest {

    @Test
    void parseResponse_completeMarker_returnsEmptyList() {
        List<String> result = BuiltInCoverageReviewer.parseResponse("#COMPLETE");
        assertThat(result).isEmpty();
    }

    @Test
    void reviewMissingFeatures_llmFailure_isAbstain_notNoGaps() {
        // 2026-07-02 false completion #2: three read-timeouts collapsed into "no gaps" and the
        // root completed with two spec resources never decomposed. A failed call is no answer.
        com.walpro.autobuilder.client.LLMClient failing = mock(com.walpro.autobuilder.client.LLMClient.class);
        org.mockito.Mockito.when(failing.ask(org.mockito.ArgumentMatchers.anyList()))
                .thenThrow(new RuntimeException("Read timed out"));
        CoverageRetrospectiveService s = new CoverageRetrospectiveService(new BuiltInCoverageReviewer(failing), CapabilityRunner.unrecorded());
        com.walpro.autobuilder.run.goal.GoalEntity done = new com.walpro.autobuilder.run.goal.GoalEntity(
                "g1", "did the books endpoint", "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        done.setStatus(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED);

        assertThat(s.reviewMissingFeatures("Build the API", List.of(done))).isEmpty();
        // The non-result variant keeps its lenient shape for the manual-review path.
        assertThat(s.findMissingFeatures("Build the API", List.of(done))).isEmpty();
        // Reviewable-but-nothing-attempted is a real "no gaps" result, not an abstain.
        assertThat(s.reviewMissingFeatures("Build the API", List.of()))
                .contains(List.of());
    }

    @Test
    void parseResponse_completeMarkerWithSurroundingText_returnsEmptyList() {
        List<String> result = BuiltInCoverageReviewer.parseResponse("After reviewing all work items, I can confirm:\n#COMPLETE");
        assertThat(result).isEmpty();
    }

    @Test
    void parseResponse_dashPrefixedLines_extractsFeatures() {
        String raw = """
                The following requirements are not covered:
                - POST /members endpoint with name validation
                - DELETE /members/{id} endpoint
                """;
        List<String> result = BuiltInCoverageReviewer.parseResponse(raw);
        assertThat(result).containsExactly(
                "POST /members endpoint with name validation",
                "DELETE /members/{id} endpoint"
        );
    }

    @Test
    void parseResponse_mixedLines_ignoresNonDashLines() {
        String raw = """
                Summary of gaps:
                - Implement GET /loans?memberId endpoint
                The above feature was removed by the planner.
                - POST /loans return endpoint
                """;
        List<String> result = BuiltInCoverageReviewer.parseResponse(raw);
        assertThat(result).containsExactly(
                "Implement GET /loans?memberId endpoint",
                "POST /loans return endpoint"
        );
    }

    @Test
    void parseResponse_nullInput_returnsEmptyList() {
        assertThat(BuiltInCoverageReviewer.parseResponse(null)).isEmpty();
    }

    @Test
    void parseResponse_blankInput_returnsEmptyList() {
        assertThat(BuiltInCoverageReviewer.parseResponse("   ")).isEmpty();
    }

    @Test
    void parseResponse_noDashLines_returnsEmptyList() {
        String raw = "All features appear to be covered by the completed subgoals.";
        assertThat(BuiltInCoverageReviewer.parseResponse(raw)).isEmpty();
    }

    @Test
    void parseResponse_dashLineWithBlankFeature_skipsIt() {
        String raw = "- \n- Real feature description\n-   \n";
        List<String> result = BuiltInCoverageReviewer.parseResponse(raw);
        assertThat(result).containsExactly("Real feature description");
    }

    /** T4-ME: another reviewer's answer is taken as it is; it is told every work item that ended, and which were done. */
    @Test
    void anotherReviewersAnswerIsTaken_andItSeesOnlyWhatEnded() {
        var reviewer = mock(CoverageReviewCapability.class);
        org.mockito.Mockito.when(reviewer.descriptor()).thenReturn(new BuiltInCoverageReviewer(
                mock(com.walpro.autobuilder.client.LLMClient.class)).descriptor());
        var asked = org.mockito.ArgumentCaptor.forClass(CoverageReviewCapability.Request.class);
        org.mockito.Mockito.when(reviewer.execute(asked.capture(), org.mockito.ArgumentMatchers.any())).thenReturn(
                new CapabilityResult.Success<>(new CoverageReviewCapability.Reviewed(List.of("lending")), List.of(), java.util.Map.of()));

        assertThat(new CoverageRetrospectiveService(reviewer, CapabilityRunner.unrecorded()).reviewMissingFeatures("Build the API",
                List.of(goal("a", com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED), goal("b", com.walpro.autobuilder.run.goal.GoalStatus.ACTIVE),
                        goal("c", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP)))).contains(List.of("lending"));
        assertThat(asked.getValue().attempted()).containsExactly(new CoverageReviewCapability.Attempted("a", true),
                new CoverageReviewCapability.Attempted("c", false));
    }

    private static com.walpro.autobuilder.run.goal.GoalEntity goal(String text, com.walpro.autobuilder.run.goal.GoalStatus status) {
        var goal = new com.walpro.autobuilder.run.goal.GoalEntity(text, text, "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        goal.setStatus(status);
        return goal;
    }
}
