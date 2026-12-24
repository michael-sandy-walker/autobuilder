package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.port.CapabilityRunner;
import com.walpro.autobuilder.port.ChatResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T1-GV: whether what a removed type did is still done; no answer never reads as done. */
class StillDoneCheckTest {

    private static final CapabilityRunner.Scope SCOPE = new CapabilityRunner.Scope("cycle-1", List.of("root"));

    private static StillDoneCheck answering(String answer) {
        LLMClient llm = mock(LLMClient.class);
        ChatResponse body = mock(ChatResponse.class);
        when(body.getFirstContent()).thenReturn(answer);
        when(llm.ask(any(), any())).thenReturn(ResponseEntity.ok(body));
        return new StillDoneCheck(new BuiltInStillDone(llm), CapabilityRunner.unrecorded());
    }

    /** T1-GV: a removed type's behaviour -- DONE names a file, GONE names none, an unreadable answer is UNKNOWN. */
    @Test
    void stillDoneReadsTheVerdictAndTheFile_andAnUnreadableAnswerIsUnknown() {
        var done = answering("VERDICT: DONE\nWHERE: app/src/main/java/x/Canvas.java\nREASON: the gradient is drawn in paint.")
                .stillDone(SCOPE, "Frame", "Use it", "class Frame {}", Map.of("app/src/main/java/x/Canvas.java", "class Canvas {}"));
        assertThat(done.verdict()).isEqualTo(StillDoneCheck.StillDone.DONE);
        assertThat(done.where()).isEqualTo("app/src/main/java/x/Canvas.java");
        assertThat(done.reason()).isEqualTo("the gradient is drawn in paint.");
        var gone = answering("VERDICT: GONE\nWHERE: NONE\nREASON: nothing draws it.").stillDone(SCOPE, "Frame", null, "o", Map.of());
        assertThat(gone.verdict()).isEqualTo(StillDoneCheck.StillDone.GONE);
        assertThat(gone.where()).isNull();
        assertThat(answering("It is probably still there.").stillDone(SCOPE, "Frame", null, "o", Map.of()).verdict())
                .isEqualTo(StillDoneCheck.StillDone.UNKNOWN);
        assertThat(answering("").stillDone(SCOPE, "Frame", null, "o", Map.of()).verdict()).isEqualTo(StillDoneCheck.StillDone.UNKNOWN);
    }

    /** T4-ME: a closure rests on it, so it is asked as an attempt; withdrawn, it is no answer. */
    @Test
    void aWithdrawnJudgeIsNoAnswer() {
        var asked = new java.util.ArrayList<CapabilityRunner.Scope>();
        var check = new StillDoneCheck(new BuiltInStillDone(mock(LLMClient.class)), new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope,
                                                  java.util.function.Predicate<O> usable) {
                asked.add(scope);
                return new CapabilityResult.Failure<>("NOT_SELECTABLE", "still-done is REVOKED", false);
            }
        });
        assertThat(check.stillDone(SCOPE, "Frame", null, "o", Map.of()).verdict()).isEqualTo(StillDoneCheck.StillDone.UNKNOWN);
        assertThat(asked).containsExactly(SCOPE);
    }
}
