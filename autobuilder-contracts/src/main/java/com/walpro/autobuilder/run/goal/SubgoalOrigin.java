package com.walpro.autobuilder.run.goal;

/**
 * T2-EI: whether a subgoal is a top-level requirement or an augmentation (nested under another subgoal, or spawned by
 * graduation or a verification residue). An extra subgoal is optional for its parent's closure.
 */
public enum SubgoalOrigin {
    REQUIRED, EXTRA
}
