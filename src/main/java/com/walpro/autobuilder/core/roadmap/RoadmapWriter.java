package com.walpro.autobuilder.core.roadmap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T4-EZ: Autobuilder writes its own roadmap -- the file the sessions working on it keep ({@code roadmap.md}) and its
 * index ({@code roadmap-overview.md} beside it). Three operations, all appending first, as the sessions do
 * ([[feedback-append-dont-rewrite-tickets]]):
 * <ul>
 *   <li><b>create</b> -- a ticket under the next free id of its tier, at the end of that tier's section, and its line
 *   at the top of the tier in the index;</li>
 *   <li><b>append</b> -- a dated note at the end of a ticket's body;</li>
 *   <li><b>mark</b> -- the ticket's status marker changed (the markers the roadmap defines), with the reason appended.</li>
 * </ul>
 * Text is never removed. Each operation re-reads the file and replaces it whole (written beside it, then moved), so
 * a reader never sees half a file. Who decides and why is recorded by the caller (the decision record, T4-FB).
 */
public final class RoadmapWriter {

    /** A ticket header: marker, id, the rest of the line. */
    static final Pattern HEADER = Pattern.compile("^- \\[(.)\\] \\*\\*(T(\\d)-[A-Z0-9-]+?)(?::|\\s)(.*)$");
    private static final Pattern TIER = Pattern.compile("^## Tier (\\d)\\b.*$");
    private static final Pattern INDEX_TIER = Pattern.compile("^## Tier (\\d)\\b(.*?)(?:\\((\\d+)\\))?\\s*$");

    private final Path roadmap;
    private final Path overview;

    public RoadmapWriter(Path roadmap) {
        this.roadmap = roadmap;
        this.overview = roadmap.resolveSibling("roadmap-overview.md");
    }

    public Path roadmap() {
        return roadmap;
    }

    /** A ticket as the roadmap holds it now: its marker and its header line. */
    public record Ticket(String id, char marker, String header) {
        public boolean live() {
            return marker == ' ' || marker == '~';
        }
    }

    public synchronized Optional<Ticket> find(String id) {
        for (String line : read(roadmap)) {
            Matcher m = HEADER.matcher(line);
            if (m.matches() && m.group(2).equals(id)) return Optional.of(new Ticket(id, m.group(1).charAt(0), line));
        }
        return Optional.empty();
    }

    /** Every ticket header of a roadmap given as text (for instance as it stood at a commit), in file order. */
    public static List<Ticket> tickets(String roadmapText) {
        List<Ticket> out = new java.util.ArrayList<>();
        for (String line : roadmapText.split("\\R", -1)) {
            Matcher m = HEADER.matcher(line);
            if (m.matches()) out.add(new Ticket(m.group(2), m.group(1).charAt(0), line));
        }
        return out;
    }

    /** A ticket's whole text, header and body, in a roadmap given as text; empty when the id is not there. */
    public static Optional<String> ticketText(String roadmapText, String id) {
        List<String> lines = java.util.Arrays.asList(roadmapText.split("\\R", -1));
        int h = headerLine(lines, id);
        if (h < 0) return Optional.empty();
        return Optional.of(String.join("\n", lines.subList(h, bodyEnd(lines, h))).stripTrailing());
    }

    /** The next free id of a tier: one past the highest suffix in use (A..Z, AA..ZZ, ...), counted over the file. */
    public synchronized String nextId(int tier) {
        String best = "";
        for (String line : read(roadmap)) {
            Matcher m = HEADER.matcher(line);
            if (!m.matches() || !m.group(3).equals(String.valueOf(tier))) continue;
            String suffix = m.group(2).substring(3);
            if (!suffix.matches("[A-Z]+")) continue;
            if (suffix.length() > best.length() || suffix.length() == best.length() && suffix.compareTo(best) > 0) {
                best = suffix;
            }
        }
        return "T" + tier + "-" + increment(best);
    }

    static String increment(String s) {
        if (s.isEmpty()) return "A";
        char[] c = s.toCharArray();
        for (int i = c.length - 1; i >= 0; i--) {
            if (c[i] != 'Z') {
                c[i]++;
                return new String(c);
            }
            c[i] = 'A';
        }
        return "A" + new String(c);
    }

    /**
     * Creates a ticket and returns its id.
     *
     * @param title     the ticket's title, one line
     * @param where     the code it concerns, in the roadmap's form (may be empty)
     * @param byline    who filed it and on what, bold after the title (e.g. "filed 2026-11-22 by Autobuilder ...")
     * @param body      its bullets, each one line, without the leading "  - "
     * @param indexLine the index's text after the id
     */
    public synchronized String create(int tier, String title, String where, String byline, List<String> body,
                                      String indexLine) {
        String id = nextId(tier);
        List<String> lines = new ArrayList<>(read(roadmap));
        int end = tierEnd(lines, tier);
        List<String> block = new ArrayList<>();
        block.add("");
        block.add("- [ ] **" + id + ": " + oneLine(title) + "**" + (where == null || where.isBlank() ? "" : " (" + oneLine(where) + ")")
                + " -- **" + oneLine(byline) + "**");
        body.forEach(b -> block.add("  - " + oneLine(b)));
        lines.addAll(end, block);
        write(roadmap, lines);
        addToIndex(tier, "- [ ] `" + id + "` -- " + oneLine(indexLine));
        return id;
    }

    /** Appends a note at the end of a ticket's body; false when the roadmap has no such ticket. */
    public synchronized boolean append(String id, String note) {
        List<String> lines = new ArrayList<>(read(roadmap));
        int at = headerLine(lines, id);
        if (at < 0) return false;
        lines.add(bodyEnd(lines, at), "  - " + oneLine(note));
        write(roadmap, lines);
        return true;
    }

    /** Sets a ticket's marker (in the roadmap and its index line) and appends why; false when there is no such ticket. */
    public synchronized boolean mark(String id, char marker, String note) {
        List<String> lines = new ArrayList<>(read(roadmap));
        int at = headerLine(lines, id);
        if (at < 0) return false;
        lines.set(at, lines.get(at).replaceFirst("^- \\[.\\]", "- [" + marker + "]"));
        write(roadmap, lines);
        append(id, note);
        if (Files.isRegularFile(overview)) {
            List<String> index = new ArrayList<>(read(overview));
            for (int i = 0; i < index.size(); i++) {
                if (index.get(i).matches("^- \\[.\\] `" + Pattern.quote(id) + "`.*")) {
                    index.set(i, index.get(i).replaceFirst("^- \\[.\\]", "- [" + marker + "]"));
                }
            }
            write(overview, index);
        }
        return true;
    }

    private void addToIndex(int tier, String line) {
        if (!Files.isRegularFile(overview)) return;
        List<String> index = new ArrayList<>(read(overview));
        for (int i = 0; i < index.size(); i++) {
            Matcher m = INDEX_TIER.matcher(index.get(i));
            if (!m.matches() || !m.group(1).equals(String.valueOf(tier))) continue;
            if (m.group(3) != null) {
                index.set(i, "## Tier " + tier + m.group(2) + "(" + (Integer.parseInt(m.group(3)) + 1) + ")");
            }
            int at = i + 1;
            while (at < index.size() && index.get(at).isBlank()) at++;
            index.add(at, line);
            write(overview, index);
            return;
        }
    }

    /**
     * Where a ticket's body ends: after its last indented line, before the next line that is neither blank nor
     * indented. A blank line inside the body (a code block, a paragraph break) does not end it (field, 2026-11-22: a
     * note landed in the middle of T2-FF, between a heading and its code block).
     */
    static int bodyEnd(List<String> lines, int header) {
        int last = header;
        for (int i = header + 1; i < lines.size(); i++) {
            String l = lines.get(i);
            if (l.isBlank()) continue;
            if (!l.startsWith("  ")) break;
            last = i;
        }
        return last + 1;
    }

    private static int headerLine(List<String> lines, String id) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = HEADER.matcher(lines.get(i));
            if (m.matches() && m.group(2).equals(id)) return i;
        }
        return -1;
    }

    /** Where a new ticket of the tier goes: right after the last non-blank line of the tier's section. */
    private static int tierEnd(List<String> lines, int tier) {
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = TIER.matcher(lines.get(i));
            if (m.matches() && m.group(1).equals(String.valueOf(tier))) {
                start = i;
                break;
            }
        }
        if (start < 0) throw new IllegalStateException("the roadmap has no section for tier " + tier);
        int next = start + 1;
        while (next < lines.size() && !lines.get(next).startsWith("## ")) next++;
        int end = next;
        while (end > start + 1 && lines.get(end - 1).isBlank()) end--;
        return end;
    }

    /** One line of ASCII: the roadmap is kept in ASCII (scripts/charset_guard.py), and model text is often not. */
    static String oneLine(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s*\\R\\s*", " ")
                .replace("\u2014", "--").replace("\u2013", "-").replace("\u2026", "...")
                .replace("\u2018", "'").replace("\u2019", "'").replace("\u201c", "\"").replace("\u201d", "\"")
                .replace("\u2192", "->").replace("\u2190", "<-").replace("\u00d7", "x").replace("\u2264", "<=")
                .replace("\u2265", ">=").replace("\u2260", "!=").replace("\u2713", "ok").replace("\u2717", "x")
                .replace("\u00a0", " ");
        t = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFKD).replaceAll("[^\\x20-\\x7e]", "");
        return t.strip();
    }

    private static List<String> read(Path p) {
        try {
            return Files.readAllLines(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("T4-EZ: cannot read " + p, e);
        }
    }

    private static void write(Path p, List<String> lines) {
        try {
            Path tmp = p.resolveSibling(p.getFileName() + ".autobuilder-tmp");
            Files.writeString(tmp, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("T4-EZ: cannot write " + p, e);
        }
    }
}
