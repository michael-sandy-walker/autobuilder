package com.walpro.autobuilder.port;

import com.walpro.autobuilder.client.dto.ChatResponse;
import com.walpro.autobuilder.client.dto.Message;
import org.springframework.http.ResponseEntity;

import java.time.Duration;
import java.util.List;

/**
 * T4-MI: asking the model. Transport, retries, limits, the circuit breaker and the recording a run can be replayed
 * from stay behind the implementation; a caller sees one conversation in and one answer out.
 */
public interface ModelPort {

    /** The model answering. */
    String model();

    /** One answer to the conversation. */
    ResponseEntity<ChatResponse> ask(List<Message> conversation);

    /** One answer to the conversation, with the reasoning effort asked for ({@code null}: the default). */
    ResponseEntity<ChatResponse> ask(List<Message> conversation, String effort);

    /** The longest a single ask may take, timeouts and retries included -- what a caller budgets per ask. */
    Duration longestAsk();
}
