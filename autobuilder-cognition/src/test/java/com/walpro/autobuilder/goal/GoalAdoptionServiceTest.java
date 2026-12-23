package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Answer;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Item;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Match;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Relation;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Request;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Unusable;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
@ExtendWith(MockitoExtension.class)
class GoalAdoptionServiceTest {

    private static final com.walpro.autobuilder.port.CapabilityRunner.Scope SCOPE =
            new com.walpro.autobuilder.port.CapabilityRunner.Scope("cycle-1", List.of("root"));

    @Mock private LLMClient llmClient;

    private GoalAdoptionService service;

    @BeforeEach
    void setUp() {
        service = new GoalAdoptionService(new BuiltInGoalEquivalence(llmClient),
                com.walpro.autobuilder.port.CapabilityRunner.unrecorded(),
                new GoalSimilarityService(mock(com.walpro.autobuilder.graph.goal.GoalGraphService.class)));
    }

    private static GoalEntity goal(String id, String desc) {
        return new GoalEntity(id, desc, "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE,
                Instant.now(), "parent", null);
    }

    private void stubLlm(String content) {
        ChatResponse body = mock(ChatResponse.class);
        when(body.getFirstContent()).thenReturn(content);
        when(llmClient.ask(anyList())).thenReturn(ResponseEntity.ok(body));
    }

    @Test
    void confidentMatch_returnsCandidate() {
        stubLlm("Match: 1\nConfidence: 0.9");
        GoalEntity orphan = goal("o-1", "Implement LoanService business logic validation");
        GoalEntity candidate = goal("c-1", "Implement LoanService methods with validation");

        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, orphan, List.of(candidate));

        assertThat(result).contains(candidate);
    }

    @Test
    void noneResponse_returnsEmpty() {
        stubLlm("Match: NONE\nConfidence: 0.95");
        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, 
                goal("o-1", "Implement loans"), List.of(goal("c-1", "Write member tests")));

        assertThat(result).isEmpty();
    }

    @Test
    void lowConfidenceMatch_returnsEmpty() {
        stubLlm("Match: 1\nConfidence: 0.5");
        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, 
                goal("o-1", "Implement loans"), List.of(goal("c-1", "Implement loan endpoint")));

        assertThat(result).isEmpty();
    }

    @Test
    void malformedResponse_returnsEmpty() {
        stubLlm("I think candidate one is a great fit!");
        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, 
                goal("o-1", "Implement loans"), List.of(goal("c-1", "Implement loan endpoint")));

        assertThat(result).isEmpty();
    }

    @Test
    void llmFailure_returnsEmpty() {
        when(llmClient.ask(anyList())).thenThrow(new RuntimeException("network"));
        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, 
                goal("o-1", "Implement loans"), List.of(goal("c-1", "Implement loan endpoint")));

        assertThat(result).isEmpty();
    }

    @Test
    void candidateSet_allCandidatesReachTheLlm_inOneCall() {
        // The string metric is measured-unreliable at ranking same-work-vs-similar-words, so
        // no fixed-size truncation may hide candidates; cost is bounded by the single call.
        stubLlm("Match: NONE\nConfidence: 0.9");
        GoalEntity orphan = goal("o-1", "Implement loan return endpoint");
        List<GoalEntity> candidates = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> goal("c-" + i, "Candidate work item number " + i))
                .toList();

        service.findAdoptiveParent(SCOPE, orphan, candidates);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).ask(captor.capture());
        String userPrompt = captor.getValue().get(1).getContent();
        long listed = userPrompt.lines().filter(l -> l.matches("^\\d+\\. .*")).count();
        assertThat(listed).isEqualTo(12);
    }

    @Test
    void outOfRangeMatchIndex_returnsEmpty() {
        stubLlm("Match: 7\nConfidence: 0.9");
        Optional<GoalEntity> result = service.findAdoptiveParent(SCOPE, 
                goal("o-1", "Implement loans"), List.of(goal("c-1", "Implement loan endpoint")));

        assertThat(result).isEmpty();
    }

    // ── T4-AJ Part B: findEquivalent ──

    @Test
    void findEquivalent_confidentMatch_returnsMatchWithConfidence() {
        stubLlm("Match: 1\nConfidence: 0.85");
        GoalEntity subject = goal("s-1", "Implement member retrieval in the service");
        GoalEntity candidate = goal("c-1", "Add member retrieval method to the service");

        Optional<GoalEntity> result =
                service.findEquivalent(SCOPE, subject, List.of(candidate));

        assertThat(result).isPresent();
        assertThat(result.get()).isSameAs(candidate);
    }

    @Test
    void findEquivalent_usesSameWorkPrompt_notTheAdoptionPrompt() {
        stubLlm("Match: NONE\nConfidence: 0.9");
        service.findEquivalent(SCOPE, goal("s-1", "Implement member retrieval"),
                List.of(goal("c-1", "Add member retrieval method")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).ask(captor.capture());
        String userPrompt = captor.getValue().get(1).getContent();
        assertThat(userPrompt).contains("SAME piece of work");
        assertThat(userPrompt).contains("NOT the same work");
        assertThat(userPrompt).doesNotContain("ORPHANED WORK ITEM");
    }

    @Test
    void findEquivalent_rendersAcceptanceCriteria_forSubjectAndCandidates() {
        stubLlm("Match: NONE\nConfidence: 0.9");
        GoalEntity subject = goal("s-1", "Implement loan creation validation returning 404");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(subject, "acceptanceCriteria", List.of("POST /loans returns 404 when bookId does not exist"));
        GoalEntity candidate = goal("c-1", "Implement loan creation validation returning 404 for members");
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(candidate, "acceptanceCriteria", List.of("POST /loans returns 404 when memberId does not exist"));

        service.findEquivalent(SCOPE, subject, List.of(candidate));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient).ask(captor.capture());
        String userPrompt = captor.getValue().get(1).getContent();
        assertThat(userPrompt).contains("bookId does not exist");
        assertThat(userPrompt).contains("memberId does not exist");
        assertThat(userPrompt).contains("different rules, different fields, or different endpoints");
    }

    @Test
    void findEquivalent_matchNotConfirmedUnderRoleSwap_returnsEmpty() {
        // List-form review proposes a match; the focused pair review with roles swapped answers
        // NONE — equivalence is symmetric, so the disagreement blocks the fold (2026-06-11 21:46
        // field finding: GET-list <-> POST-return matched at 0.9 one way, NONE at 1.0 the other).
        ChatResponse forward = mock(ChatResponse.class);
        when(forward.getFirstContent()).thenReturn("Match: 1\nConfidence: 0.9");
        ChatResponse backward = mock(ChatResponse.class);
        when(backward.getFirstContent()).thenReturn("Match: NONE\nConfidence: 1.0");
        when(llmClient.ask(anyList())).thenReturn(ResponseEntity.ok(forward), ResponseEntity.ok(backward));

        Optional<GoalEntity> result = service.findEquivalent(SCOPE, 
                goal("s-1", "Implement GET /loans?memberId={id} endpoint"),
                List.of(goal("c-1", "Implement POST /loans/{id}/return endpoint")));

        assertThat(result).isEmpty();
        org.mockito.Mockito.verify(llmClient, org.mockito.Mockito.times(2)).ask(anyList());
    }

    @Test
    void findEquivalent_confirmedBothDirections_returnsMatch() {
        stubLlm("Match: 1\nConfidence: 0.9"); // same answer both directions — confirmed
        Optional<GoalEntity> result = service.findEquivalent(SCOPE, 
                goal("s-1", "Implement member retrieval in the service"),
                List.of(goal("c-1", "Add member retrieval method to the service")));

        assertThat(result).isPresent();
        org.mockito.Mockito.verify(llmClient, org.mockito.Mockito.times(2)).ask(anyList());
    }

    @Test
    void findEquivalent_refusedPair_isMemoizedAndNeverReReviewed() {
        ChatResponse forward = mock(ChatResponse.class);
        when(forward.getFirstContent()).thenReturn("Match: 1\nConfidence: 0.9");
        ChatResponse backward = mock(ChatResponse.class);
        when(backward.getFirstContent()).thenReturn("Match: NONE\nConfidence: 1.0");
        when(llmClient.ask(anyList())).thenReturn(ResponseEntity.ok(forward), ResponseEntity.ok(backward));

        GoalEntity subject = goal("s-1", "Implement GET /loans?memberId={id} endpoint");
        GoalEntity candidate = goal("c-1", "Implement POST /loans/{id}/return endpoint");
        java.util.Set<String> memo = new java.util.HashSet<>();

        assertThat(service.findEquivalent(SCOPE, subject, List.of(candidate), memo)).isEmpty();
        assertThat(memo).containsExactly(GoalAdoptionService.pairKey(subject, candidate));

        // Second pass, same pair (either orientation): no further LLM calls at all.
        assertThat(service.findEquivalent(SCOPE, subject, List.of(candidate), memo)).isEmpty();
        assertThat(service.findEquivalent(SCOPE, candidate, List.of(subject), memo)).isEmpty();
        org.mockito.Mockito.verify(llmClient, org.mockito.Mockito.times(2)).ask(anyList());
    }

    @Test
    void findEquivalent_noneOrLowConfidence_returnsEmpty() {
        stubLlm("Match: 1\nConfidence: 0.4");
        Optional<GoalEntity> result = service.findEquivalent(SCOPE, 
                goal("s-1", "Implement member retrieval"),
                List.of(goal("c-1", "Add member retrieval method")));

        assertThat(result).isEmpty();
    }

    /** T4-ME: another comparison's answer decides, by id; a question about a goal of the run is an attempt, one about an input is not. */
    @Test
    void anotherComparisonsMatchIsTakenByItsId_andOnlyQuestionsOfTheRunAreAttempts() {
        var asked = new java.util.ArrayList<Request>();
        var answers = new java.util.ArrayDeque<Answer>(List.of(new Match("c-2", "same files"), new Match("s-1", ""),
                new Match("nobody", ""), new Match("ours", ""), new Unusable("bad format", "raw")));
        var comparison = mock(GoalEquivalenceCapability.class);
        when(comparison.descriptor()).thenReturn(new BuiltInGoalEquivalence(llmClient).descriptor());
        when(comparison.execute(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            asked.add(call.getArgument(0));
            return new CapabilityResult.Success<>(answers.remove(), List.of(), java.util.Map.of());
        });
        var attempts = new java.util.ArrayList<CapabilityRunner.Scope>();
        var host = new GoalAdoptionService(comparison, new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope,
                                                  java.util.function.Predicate<O> usable) {
                attempts.add(scope);
                return CapabilityRunner.unrecorded().run(capability, request, scope, usable);
            }
        }, new GoalSimilarityService(mock(com.walpro.autobuilder.graph.goal.GoalGraphService.class)));
        var subject = goal("s-1", "store ink");
        var second = goal("c-2", "keep ink");

        assertThat(host.findEquivalent(SCOPE, subject, List.of(goal("c-1", "pour water"), second))).contains(second);
        assertThat(asked).extracting(Request::relation).containsOnly(Relation.SAME_WORK).hasSize(2);
        assertThat(asked.get(1).item().id()).as("asked again with the two swapped").isEqualTo("c-2");
        assertThat(host.findAdoptiveParent(SCOPE, subject, List.of(second))).as("an id that was not asked about").isEmpty();
        assertThat(attempts).containsExactly(SCOPE, SCOPE, SCOPE);

        var ours = new Item("ours", "store ink", List.of());
        assertThat(host.sameWork("ink", ours, new Item("brought", "keep ink", List.of()))).isTrue();
        assertThat(host.sameWork("ink", ours, new Item("brought", "keep ink", List.of()))).as("no usable answer").isFalse();
        assertThat(attempts).hasSize(3);
    }

    /** T4-ME: a project without a specification is still another project, so its goals are asked about as such. */
    @Test
    void goalsOfTwoProjectsAreAskedAboutAsSuch_alsoWithoutASpecification() {
        var asked = new java.util.ArrayList<Request>();
        var comparison = mock(GoalEquivalenceCapability.class);
        when(comparison.descriptor()).thenReturn(new BuiltInGoalEquivalence(llmClient).descriptor());
        when(comparison.execute(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            asked.add(call.getArgument(0));
            return new BuiltInGoalEquivalence(llmClient).execute(call.getArgument(0), call.getArgument(1));
        });
        var sent = new java.util.ArrayList<List<Message>>();
        when(llmClient.ask(org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            sent.add(call.getArgument(0));
            return null;
        });

        new GoalAdoptionService(comparison, CapabilityRunner.unrecorded(), mock(GoalSimilarityService.class))
                .sameWork("", new Item("ours", "keep ink", List.of()), new Item("brought", "keep ink", List.of()));

        assertThat(asked).singleElement().satisfies(r -> assertThat(r.purpose()).isEmpty());
        assertThat(sent).singleElement().satisfies(m -> assertThat(m.get(1).getContent()).startsWith("BOTH PROJECTS ARE FOR:"));
    }
}
