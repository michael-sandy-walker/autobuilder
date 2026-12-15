package com.walpro.autobuilder.model;

/**
 * The verdict on a candidate, or an assessment's vote on it.
 *
 * <p>{@link #NOT_EVALUATED}: no judgement on a candidate was made -- an assessment abstained (the model's answer could
 * not be read, a heuristic has no opinion), or there was nothing to judge (no candidate was built this cycle). The
 * outcome's message says which. Every reader of the verdict asks only "accepted?" or "rejected?", so the two causes
 * share one value (2026-12-08, T4-MG); split them when a reader needs to act on the difference.
 */
public enum MutationAcceptanceState {
    ACCEPTED,
    REJECTED,
    NOT_EVALUATED
}
