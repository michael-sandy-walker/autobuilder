package com.walpro.autobuilder.core.propose;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-FC: Autobuilder's own roadmap as the drafter reads it -- one line per ticket: its id, its status and the start of
 * its title. The drafter names an existing ticket instead of drafting a new one when one already covers a finding.
 */
public final class RoadmapIndex {

    private static final Pattern TICKET = Pattern.compile("^- \\[(.)\\] \\*\\*(T\\d-[A-Z0-9-]+?)(?::|\\s)\\s*(.*?)\\*\\*",
            Pattern.MULTILINE);

    private RoadmapIndex() {
    }

    public static List<String> of(Path roadmap) {
        try {
            return Files.isRegularFile(roadmap) ? of(Files.readString(roadmap, StandardCharsets.UTF_8)) : List.of();
        } catch (IOException e) {
            return List.of();
        }
    }

    static List<String> of(String text) {
        List<String> lines = new ArrayList<>();
        Matcher m = TICKET.matcher(text);
        while (m.find()) {
            String status = switch (m.group(1)) {
                case "x" -> "closed";
                case " " -> "open";
                // T4-FG: the roadmap's own markers (scripts/next_work.py). "~" was read as "deferred" since the port
                // from the drafter script, so the model saw work in progress as set aside.
                case "~" -> "in progress";
                case ">" -> "deferred";
                case "n" -> "declined";
                case "o" -> "obsoleted";
                case "s" -> "subsumed";
                case "r" -> "retracted";
                case "-" -> "dropped";
                default -> m.group(1);
            };
            String title = m.group(3);
            lines.add(m.group(2) + " [" + status + "] " + (title.length() <= 90 ? title : title.substring(0, 90)));
        }
        return lines;
    }
}
