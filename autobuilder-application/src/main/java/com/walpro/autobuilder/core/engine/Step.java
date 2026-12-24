package com.walpro.autobuilder.core.engine;

/** What a strategy wants to happen next. */
public sealed interface Step {

    /** @param capability the one to use, by its name in the catalogue the strategy was given */
    record Use(String capability) implements Step {}

    /** Nothing more in this cycle. */
    record EndCycle(String why) implements Step {}
}
