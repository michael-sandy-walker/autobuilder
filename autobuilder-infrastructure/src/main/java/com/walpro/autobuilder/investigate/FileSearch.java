package com.walpro.autobuilder.investigate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Search and reading in logs and project files, bounded in what one look returns: search, read and count in a log; list,
 * find and open in a project as it is now. No model is needed for it; an investigator is one user of it.
 *
 * <p>Nothing here knows what the logs look like: a look is generic over lines of text, so a log that changes its format
 * changes nothing here.
 */
public final class FileSearch {

    static final int MAX_MATCHES = 25;
    static final int MAX_READ_LINES = 60;
    static final int MAX_LINE_CHARS = 300;
    static final int MAX_RESULT_CHARS = 5000;

    private FileSearch() {}

    private static final Pattern NAME = Pattern.compile("[\\w$][\\w./$-]*[\\w$]");

    /**
     * The project files {@code text} names, in its order: by path, by file name, or by a file name without its extension
     * written with a capital, as a class is ({@code LoanService.createLoan}). A name several files share names none.
     */
    public static List<String> namedIn(String text, ProjectTree tree) {
        List<String> paths = tree.files().stream().map(f -> f.toString().replace('\\', '/')).toList();
        var named = new LinkedHashSet<String>();
        Matcher word = NAME.matcher(text);
        while (word.find()) {
            String name = word.group();
            String owner = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
            List<String> found = paths.stream().filter(p -> p.equals(name) || p.endsWith("/" + name)).toList();
            if (found.isEmpty() && name.contains("/")) {   // the right file in a folder that is not its own
                String file = name.substring(name.lastIndexOf('/'));
                found = paths.stream().filter(p -> p.endsWith(file)).toList();
            }
            if (found.isEmpty() && Character.isUpperCase(owner.charAt(0))) {
                found = paths.stream().filter(p -> stem(p).equals(owner)).toList();
            }
            if (found.size() == 1) named.add(found.get(0));
        }
        return List.copyOf(named);
    }

    private static String stem(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        return file.contains(".") ? file.substring(0, file.indexOf('.')) : file;
    }

    /** Runs one probe; a malformed probe is answered with what was wrong, so the model can correct it. */
    public static String run(String verb, String args, Map<String, List<String>> logs, ProjectTree tree) {
        switch (verb) {
            case "search", "read", "count" -> {
                String[] parts = args.split("\\s+", 2);
                List<String> lines = logs.get(parts[0]);
                if (lines == null) {
                    return "There is no log named " + parts[0] + ". The logs are: " + String.join(", ", logs.keySet()) + ".";
                }
                String rest = parts.length > 1 ? parts[1].strip() : "";
                if (verb.equals("read")) return read(lines, rest, "A read takes two line numbers: #Probe read <log> <first line> <last line>.");
                Pattern p = compile(rest);
                if (p == null) return "The regex does not compile: " + rest + ".";
                return verb.equals("count") ? count(lines, p) : search(lines, p);
            }
            case "files", "find", "open" -> {
                if (tree == null) return "There are no project files to probe here; only the logs.";
                if (verb.equals("open")) {
                    String[] parts = args.split("\\s+", 2);
                    List<String> lines = tree.lines(unquote(parts[0]));
                    if (lines == null) return "There is no readable project file " + parts[0] + ". Use #Probe files <regex> to find its path.";
                    return read(lines, parts.length > 1 ? parts[1] : "1 " + MAX_READ_LINES,
                            "An open takes a path and two line numbers: #Probe open <path> <first line> <last line>.");
                }
                Pattern p = compile(args);
                if (p == null) return "The regex does not compile: " + args + ".";
                return verb.equals("files") ? files(tree, p) : find(tree, p);
            }
            default -> {
                return "Unknown probe " + verb + ".";
            }
        }
    }

    private static Pattern compile(String regex) {
        try {
            return Pattern.compile(unquote(regex), Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    private static String files(ProjectTree tree, Pattern p) {
        List<String> paths = tree.matchingPaths(p);
        if (paths.isEmpty()) return "No project file path matches.";
        List<String> shown = paths.subList(0, Math.min(paths.size(), ProjectTree.MAX_FILES_LISTED));
        return paths.size() + " matching paths" + (shown.size() < paths.size() ? ", the first " + shown.size() : "")
                + ":\n" + String.join("\n", shown) + "\n";
    }

    private static String find(ProjectTree tree, Pattern p) {
        StringBuilder sb = new StringBuilder();
        int total = 0;
        int shown = 0;
        for (var f : tree.files()) {
            String rel = f.toString().replace('\\', '/');
            List<String> lines = tree.lines(rel);
            if (lines == null) continue;
            for (int i = 0; i < lines.size(); i++) {
                if (!p.matcher(lines.get(i)).find()) continue;
                total++;
                if (shown < MAX_MATCHES && sb.length() < MAX_RESULT_CHARS) {
                    sb.append(rel).append(':').append(i + 1).append(": ").append(cut(lines.get(i).strip())).append('\n');
                    shown++;
                }
            }
        }
        if (total == 0) return "No line in the project's files matches.";
        return total + " matching lines" + (shown < total ? ", the first " + shown + ":" : ":") + "\n" + sb;
    }

    private static String search(List<String> lines, Pattern p) {
        StringBuilder sb = new StringBuilder();
        int total = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (!p.matcher(lines.get(i)).find()) continue;
            total++;
            if (total <= MAX_MATCHES && sb.length() < MAX_RESULT_CHARS) {
                sb.append(i + 1).append(": ").append(cut(lines.get(i))).append('\n');
            }
        }
        if (total == 0) return "No line matches.";
        int shown = (int) sb.chars().filter(c -> c == '\n').count();
        return total + " matching lines" + (shown < total ? ", the first " + shown + ":" : ":") + "\n" + sb;
    }

    private static String count(List<String> lines, Pattern p) {
        long n = lines.stream().filter(l -> p.matcher(l).find()).count();
        return n + " matching lines.";
    }

    private static String read(List<String> lines, String args, String usage) {
        String[] parts = args.trim().split("\\s+");
        int first;
        int last;
        try {
            first = Integer.parseInt(parts[0]);
            last = parts.length > 1 ? Integer.parseInt(parts[1]) : first + MAX_READ_LINES - 1;
        } catch (NumberFormatException e) {
            return usage;
        }
        if (lines.isEmpty()) return "It is empty.";
        first = Math.max(1, first);
        last = Math.min(lines.size(), Math.min(last, first + MAX_READ_LINES - 1));
        if (first > lines.size()) return "It has only " + lines.size() + " lines.";
        StringBuilder sb = new StringBuilder();
        for (int i = first; i <= last && sb.length() < MAX_RESULT_CHARS; i++) {
            sb.append(i).append(": ").append(cut(lines.get(i - 1))).append('\n');
        }
        return sb.toString();
    }

    private static String cut(String line) {
        return line.length() <= MAX_LINE_CHARS ? line : line.substring(0, MAX_LINE_CHARS) + " ...";
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'")
                || s.startsWith("/") && s.endsWith("/"))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }
}
