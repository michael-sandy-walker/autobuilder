package com.walpro.autobuilder.client;

import com.walpro.autobuilder.client.dto.ChatRequest;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The client with its output bound: a runaway is never asked again identically, a clean cut is asked again with
 * more room, and neither counts against the circuit breaker.
 */
class LLMClientOutputBoundsTest {

    private LlmCircuitBreaker breaker;
    private RestTemplate rest;
    private LLMClient client;
    private final List<ChatRequest> sent = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        breaker = spy(new LlmCircuitBreaker());
        rest = mock(RestTemplate.class);
        client = new LLMClient(breaker);
        set("apiUrl", "http://test/v1/chat/completions");
        set("apiKey", "k");
        set("model", "m");
        set("readTimeoutMs", 5000);
        set("retryMaxAttempts", 3);
        set("retryDelayMs", 0L);
        set("restTemplate", rest);
        set("outputBoundsEnabled", true);
        set("outputBounds", new OutputBounds(1000));
        set("contextWindowTokens", 32_768);
    }

    private void set(String field, Object value) throws Exception {
        Field f = LLMClient.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(client, value);
    }

    private static ResponseEntity<ChatResponse> answer(String finish, String content, int tokens, int promptTokens) {
        ResponseEntity<ChatResponse> r = answer(finish, content, tokens);
        r.getBody().getUsage().setPromptTokens(promptTokens);
        return r;
    }

    private static ResponseEntity<ChatResponse> answer(String finish, String content, int tokens) {
        ChatResponse r = new ChatResponse();
        ChatResponse.Choice c = new ChatResponse.Choice();
        c.setMessage(new Message("assistant", content));
        c.setFinishReason(finish);
        r.setChoices(List.of(c));
        ChatResponse.Usage u = new ChatResponse.Usage();
        u.setCompletionTokens(tokens);
        r.setUsage(u);
        return ResponseEntity.ok(r);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void answers(ResponseEntity<ChatResponse> first, ResponseEntity<ChatResponse>... rest) {
        ArgumentCaptor<HttpEntity> entity = ArgumentCaptor.forClass(HttpEntity.class);
        when(this.rest.exchange(any(String.class), any(), entity.capture(), any(Class.class))).thenAnswer(inv -> {
            ChatRequest r = (ChatRequest) ((HttpEntity) inv.getArgument(2)).getBody();
            sent.add(new ChatRequest(r.getModel(), r.getMessages(), r.getTemperature(), r.getReasoningEffort(),
                    r.getMaxTokens(), r.getFrequencyPenalty()));
            return sent.size() == 1 || rest.length == 0 ? first : rest[Math.min(sent.size() - 2, rest.length - 1)];
        });
    }

    private final List<Message> msg = List.of(new Message("user", "write the class"));

    @Test
    @SuppressWarnings("unchecked")
    void aRunawayIsAskedAgainWithAChangedRequestNeverIdentically() {
        answers(answer("length", OutputBoundsTest.runaway(), 1000), answer("stop", OutputBoundsTest.clean(20), 400));

        ChatResponse got = client.ask(msg).getBody();

        assertThat(got.getChoices().get(0).getFinishReason()).isEqualTo("stop");
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).getMaxTokens()).as("every call is capped").isEqualTo(1000);
        assertThat(sent.get(0).getFrequencyPenalty()).isNull();
        assertThat(sent.get(1).getFrequencyPenalty()).as("the probe's first rescue").isEqualTo(0.5);
        assertThat(sent.get(1).getMaxTokens()).as("the rescue keeps the cap the runaway ran into").isEqualTo(1000);
        verify(breaker, never()).recordNetworkFailure();
    }

    /** field128: one question needs more reasoning than the run's budget; the rest of the run keeps it. */
    @Test
    @SuppressWarnings("unchecked")
    void aCallsOwnEffortStandsForThatCallOnly_andAnEndpointSentNoneStaysSentNone() {
        answers(answer("stop", OutputBoundsTest.clean(20), 400));
        org.springframework.test.util.ReflectionTestUtils.setField(client, "reasoningEffort", "none");

        client.ask(msg, "low");
        client.ask(msg);
        org.springframework.test.util.ReflectionTestUtils.setField(client, "reasoningEffort", "");
        client.ask(msg, "low");

        assertThat(sent).extracting(ChatRequest::getReasoningEffort).containsExactly("low", "none", null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRunawayThroughEveryVariantIsReturnedAsItIs_notThrown_andNotABreakerFailure() {
        answers(answer("length", OutputBoundsTest.runaway(), 1000));

        ChatResponse got = client.ask(msg).getBody();

        assertThat(got.getChoices().get(0).getFinishReason()).isEqualTo("length");
        assertThat(sent).hasSize(1 + OutputBounds.RUNAWAY_VARIANTS.size());
        assertThat(sent.get(2).getTemperature()).isEqualTo(0.4);
        verify(breaker, never()).recordNetworkFailure();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCleanAnswerCutByTheCapIsAskedAgainWithMoreRoom() {
        answers(answer("length", OutputBoundsTest.clean(300), 1000), answer("stop", OutputBoundsTest.clean(320), 1200));

        client.ask(msg);

        assertThat(sent).extracting(ChatRequest::getMaxTokens).containsExactly(1000, 1500);
        assertThat(sent.get(1).getFrequencyPenalty()).as("the same request, only bigger").isNull();
    }
    /**
     * T6-T: an answer that filled the context is asked again with a note naming the room left -- never the same
     * request, and never with a cap above that room.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAnswerThatFilledTheContextIsAskedAgainWithANoteNamingTheRoom() throws Exception {
        set("contextWindowTokens", 2_000);
        answers(answer("length", OutputBoundsTest.clean(300), 1000, 1000), answer("stop", OutputBoundsTest.clean(20), 400, 1050));

        ChatResponse got = client.ask(msg).getBody();

        assertThat(got.getChoices().get(0).getFinishReason()).isEqualTo("stop");
        assertThat(sent).hasSize(2);
        String asked = sent.get(1).getMessages().get(sent.get(1).getMessages().size() - 1).getContent();
        assertThat(asked).startsWith("write the class").contains("only about 1000 tokens are left", "no drafts");
        assertThat(sent.get(1).getMaxTokens()).isLessThanOrEqualTo(1000);
        assertThat(sent.get(1).getFrequencyPenalty()).isNull();
        assertThat(msg.get(0).getContent()).as("the caller's conversation is not changed").isEqualTo("write the class");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAnswerThatKeepsFillingTheContextIsReturnedAfterTheRescues() throws Exception {
        set("contextWindowTokens", 2_000);
        answers(answer("length", OutputBoundsTest.clean(300), 1000, 1000));

        ChatResponse got = client.ask(msg).getBody();

        assertThat(got.getChoices().get(0).getFinishReason()).isEqualTo("length");
        assertThat(sent).hasSize(1 + OutputBounds.CONTEXT_RESCUES.size());
        assertThat(sent.get(2).getMessages().get(0).getContent()).contains("the smallest such set");
        verify(breaker, never()).recordNetworkFailure();
    }

    /** A clean cut grows the cap -- but never past the room the prompt leaves. */
    @Test
    @SuppressWarnings("unchecked")
    void aGrownCapNeverExceedsTheRoomThePromptLeaves() throws Exception {
        set("contextWindowTokens", 1_500);
        answers(answer("length", OutputBoundsTest.clean(300), 1000, 300), answer("stop", OutputBoundsTest.clean(320), 1100, 300));

        client.ask(msg);

        assertThat(sent).extracting(ChatRequest::getMaxTokens).containsExactly(1000, 1200);
    }

    /** T1-ID: a prompt of roughly {@code tokens} tokens at the budget's ~4 characters per token. */
    private static List<Message> promptOf(int tokens) {
        return List.of(new Message("system", "rules"), new Message("user", "x".repeat(tokens * 4)));
    }

    @Test
    void aPromptOverTheWindowIsNotSent() {
        assertThatThrownBy(() -> client.ask(promptOf(33_000)))
                .isInstanceOf(PromptOverWindowException.class).hasMessageContaining("not sent");
        verifyNoInteractions(rest);
        verify(breaker, never()).recordNetworkFailure();
    }

    @Test
    void anAnswerToAPromptTheServerCutIsThrownAway() {
        // The estimate said ~31,000 (under the window); the server reports the half it kept.
        answers(answer("stop", "#NoDiff", 10, 16_386));

        assertThatThrownBy(() -> client.ask(promptOf(31_000)))
                .isInstanceOf(PromptOverWindowException.class).hasMessageContaining("thrown away");
    }

    @Test
    void aLargePromptUnderTheWindowIsAnswered() {
        answers(answer("stop", "done", 10, 30_500));

        assertThat(client.ask(promptOf(30_000)).getBody().getFirstContent()).isEqualTo("done");
    }
}
