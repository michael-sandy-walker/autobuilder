package com.walpro.autobuilder.run.build;

import java.util.regex.Pattern;

/** Whether a goal's specification asks for tests: the word test(s), never a framework name (those are ecosystem data). */
public final class TestRequirement {

    private static final Pattern TEST_WORD = Pattern.compile("(?i)\\btests?\\b");

    private TestRequirement() {}

    public static boolean statedIn(String spec) {
        return spec != null && TEST_WORD.matcher(spec).find();
    }
}
