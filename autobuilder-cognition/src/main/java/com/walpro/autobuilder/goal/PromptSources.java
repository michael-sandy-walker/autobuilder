package com.walpro.autobuilder.goal;

import java.util.Map;

/** Source files as a prompt shows them. */
final class PromptSources {
    private PromptSources() {
    }

    /** Each file under its path, one longer than {@code budget} characters cut there and marked as cut. */
    static String listing(Map<String, String> sources, int budget) {
        if (sources.isEmpty()) return "(none)";
        StringBuilder sb = new StringBuilder();
        sources.forEach((path, text) -> sb.append("--- ").append(path).append(" ---\n")
                .append(text.length() <= budget ? text : text.substring(0, budget) + "\n... (the rest of this file is left out)")
                .append('\n'));
        return sb.toString();
    }
}
