package com.walpro.autobuilder.client;

import org.springframework.web.client.ResourceAccessException;

/**
 * T1-ID: a model call whose prompt does not fit the model's context window, not answered. The model server keeps only
 * the last half of such a prompt, so the model would answer without its start -- the goal and the specification. A
 * {@link ResourceAccessException}, so every caller's handling of an unanswered call applies; it is thrown before or
 * after the exchange, never counted by the circuit breaker (the model is not down).
 */
public class PromptOverWindowException extends ResourceAccessException {

    private final int estimatedTokens;
    private final int contextWindow;

    public PromptOverWindowException(String message, int estimatedTokens, int contextWindow) {
        super(message);
        this.estimatedTokens = estimatedTokens;
        this.contextWindow = contextWindow;
    }

    public int estimatedTokens() {
        return estimatedTokens;
    }

    public int contextWindow() {
        return contextWindow;
    }
}
