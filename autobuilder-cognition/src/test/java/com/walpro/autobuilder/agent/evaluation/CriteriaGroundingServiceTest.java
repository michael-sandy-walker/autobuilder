package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CriteriaGroundingServiceTest {

    @Mock private LLMClient llmClient;
    private CriteriaGroundingService service;

    private static final CapabilityRunner.Scope SCOPE = new CapabilityRunner.Scope("cycle-1", List.of("goal-1"));

    @BeforeEach
    void setUp() {
        service = new CriteriaGroundingService(new BuiltInCriteriaGrounder(llmClient), CapabilityRunner.unrecorded());
    }

    private static final String SPEC = """
            Evolve the application into a library book-lending REST API.
            Loans: POST /loans (404 if book or member not found; 409 if book already on loan;
            a member may hold at most 3 active loans — 422 if exceeded).
            Invalid input returns HTTP 400 with JSON body {"message": "<reason>"}.
            """;

    private void stubLlm(String content) {
        ChatResponse body = mock(ChatResponse.class);
        when(body.getFirstContent()).thenReturn(content);
        when(llmClient.ask(anyList())).thenReturn(ResponseEntity.ok(body));
    }

    @Test
    void classifiesGroundedAndAuthored() {
        // Run 19's exact shapes: a spec-stated status rule vs the compile-diagnostic fossil.
        stubLlm("1. ✓ POST /loans returns 422 when the member exceeds the loan limit\n"
                + "2. ✗ LoanService.createLoan validates that bookId and memberId are strings");
        Map<Integer, Boolean> out = service.classifyGrounded(SCOPE, SPEC, List.of(
                "POST /loans returns 422 when the member exceeds the loan limit",
                "LoanService.createLoan validates that bookId and memberId are strings"));
        assertThat(out).containsEntry(1, true).containsEntry(2, false);
    }

    @Test
    void abstainsOnLlmFailure_returnsEmpty() {
        when(llmClient.ask(anyList())).thenThrow(new RuntimeException("timeout"));
        assertThat(service.classifyGrounded(SCOPE, SPEC, List.of("anything"))).isEmpty();
    }

    @Test
    void abstainsOnUnparseableAnswer_returnsEmpty() {
        stubLlm("I think these requirements look reasonable overall.");
        assertThat(service.classifyGrounded(SCOPE, SPEC, List.of("anything"))).isEmpty();
    }

    @Test
    void cachesPerSpecAndCriterion_noSecondLlmCall() {
        stubLlm("1. ✓ POST /loans returns 422 when the member exceeds the loan limit");
        List<String> criteria = List.of("POST /loans returns 422 when the member exceeds the loan limit");
        service.classifyGrounded(SCOPE, SPEC, criteria);
        Map<Integer, Boolean> second = service.classifyGrounded(SCOPE, SPEC, criteria);
        assertThat(second).containsEntry(1, true);
        verify(llmClient, times(1)).ask(anyList());
    }

    @Test
    void emptyInputs_returnEmptyWithoutLlmCall() {
        assertThat(service.classifyGrounded(SCOPE, null, List.of("x"))).isEmpty();
        assertThat(service.classifyGrounded(SCOPE, SPEC, List.of())).isEmpty();
        verifyNoInteractions(llmClient);
    }

    /** T4-ME: another grounder's verdicts decide; one it leaves open is asked about once more by itself, then stays open. */
    @Test
    void anothersVerdictsDecide_andACriterionLeftOutIsAskedOnceMoreAlone() {
        var grounder = mock(CriteriaGroundingCapability.class);
        when(grounder.descriptor()).thenReturn(new BuiltInCriteriaGrounder(llmClient).descriptor());
        var asked = new java.util.ArrayList<List<String>>();
        when(grounder.execute(any(), any())).thenAnswer(call -> {
            List<String> criteria = call.<CriteriaGroundingCapability.Request>getArgument(0).criteria();
            asked.add(criteria);
            return new CapabilityResult.Success<CriteriaGroundingCapability.Answer>(new CriteriaGroundingCapability.Judged(
                    criteria.stream().map(c -> new CriteriaGroundingCapability.Verdict(c.startsWith("open")
                            ? CriteriaGroundingCapability.Finding.NOT_JUDGED : c.startsWith("ours")
                            ? CriteriaGroundingCapability.Finding.ADDED : CriteriaGroundingCapability.Finding.STATED, "", ""))
                            .toList()), List.of(), Map.of());
        });
        var host = new CriteriaGroundingService(grounder, CapabilityRunner.unrecorded());

        assertThat(host.classifyGrounded(SCOPE, SPEC, List.of("theirs", "open", "ours")))
                .containsExactly(Map.entry(1, true), Map.entry(3, false));
        assertThat(asked).containsExactly(List.of("theirs", "open", "ours"), List.of("open"));
    }

    @Test
    void autobuildersOwnSentenceIsNotPutToTheModel() {
        assertThat(service.classifyGrounded(SCOPE, SPEC, List.of(com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION)))
                .containsExactly(Map.entry(1, false));
        verifyNoInteractions(llmClient);
    }

    /** Withdrawn in the project journal, it says nothing: every criterion counts as stated, and nothing pauses. */
    @Test
    void aWithdrawnGrounderIsNoAnswer() {
        var host = new CriteriaGroundingService(new BuiltInCriteriaGrounder(llmClient), new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(com.walpro.autobuilder.capability.api.Capability<I, O> capability, I request,
                                                  Scope scope, java.util.function.Predicate<O> usable) {
                return new CapabilityResult.Failure<>("NOT_SELECTABLE", "criteria-grounding is REVOKED", false);
            }
        });
        assertThat(host.classifyGrounded(SCOPE, SPEC, List.of("anything"))).isEmpty();
        verifyNoInteractions(llmClient);
    }
}
