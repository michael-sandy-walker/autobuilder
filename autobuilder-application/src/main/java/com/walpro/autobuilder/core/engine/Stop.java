package com.walpro.autobuilder.core.engine;

/**
 * A decision to stop the run.
 *
 * @param reason      the reason the run pauses with
 * @param exhausts    whether the goal counts as exhausted
 * @param streak      how many times in a row what led here happened (for the pause event)
 * @param lastLook    whether finished work is looked for first; the run stops only when there is none
 * @param explanation what the log tells a person
 */
public record Stop(String reason, boolean exhausts, int streak, boolean lastLook, String explanation) {

    static Stop unlessWorkIsFinished(String reason, boolean exhausts, int streak, String explanation) {
        return new Stop(reason, exhausts, streak, true, explanation);
    }

    public static Stop now(String reason, boolean exhausts, int streak, String explanation) {
        return new Stop(reason, exhausts, streak, false, explanation);
    }
}
