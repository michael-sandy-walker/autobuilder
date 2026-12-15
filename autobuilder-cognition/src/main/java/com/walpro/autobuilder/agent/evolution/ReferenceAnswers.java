package com.walpro.autobuilder.agent.evolution;

/**
 * A kept reference project the built-in evolution may ask (T4-EI, T4-ER). T4-MN: owned by the provider, implemented
 * by {@code ReferenceConsultation}, so the provider does not depend on the input services behind it.
 */
public interface ReferenceAnswers {

    /** What the kept source already answered, for a prompt, within {@code budgetTokens}; null when nothing. */
    String answersBlock(int budgetTokens);

    /** The offer for a prompt, or null when the current work adapts nothing with a reference kept. */
    String offerBlock();

    /** The reply to send back when {@code reply} asks the reference a question, or null. Never throws. */
    String answer(String reply, String cycleId);
}
