package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.walpro.autobuilder.core.propose.PyText.cut;
import static com.walpro.autobuilder.core.propose.PyText.json;
import static com.walpro.autobuilder.core.propose.PyText.str;

/**
 * T4-FC: the evidence of one finished run, built structurally (no model) from what the run left in its project
 * directory -- the digest the ticket drafter was measured on (T4-EZ, 2026-11-18, the script's v2), ported section for
 * section: the ticket the run was given, the yardstick result when someone recorded one, the requirements the loop
 * added on its own, then the run's course from its behaviour log and its {@code meta/} files.
 */
public final class RunDigest {

    static final int BUDGET = 36_000;
    /** Where the yardstick's result on the run's final files is put -- by the operator or a harness; the loop never writes it. */
    public static final String YARDSTICK_RESULT = "meta/yardstick-result.txt";

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(JsonParser.Feature.ALLOW_NON_NUMERIC_NUMBERS);

    private RunDigest() {
    }

    public static String of(Path project) {
        List<JsonNode> events = events(project.resolve("logs/behaviour.ndjson"));
        JsonNode goals = com.walpro.autobuilder.run.goal.LegacyGoalDefinition.asLegacyTree(read(project.resolve("meta/GoalStack.json")));
        return "TICKET (the operator's text the run was given):\n" + cut(ticket(project, goals), 2500)
                + "\n\nYARDSTICK RESULT (the operator's own check of the run's final result; the loop never saw it):\n"
                + first(outcome(project), 3000)
                + "\n\nREQUIREMENTS THE LOOP ADDED (criteria its own grounding check found NOT stated by the ticket):\n"
                + first(authored(goals), 3000) + "\n\n" + course(project, events);
    }

    // --- the head ------------------------------------------------------------------------------------------------

    static String ticket(Path project, JsonNode goals) {
        Path seed = project.resolve("bootstrap/seed.txt");
        if (Files.isRegularFile(seed)) return readString(seed);
        JsonNode inputs = read(project.resolve("meta/inputs.json"));
        for (JsonNode i : inputs.path("inputs")) {
            if ("seed".equals(i.path("kind").asText())) return i.path("content").asText("");
        }
        for (JsonNode g : goalNodes(goals)) {
            if ("GOAL".equals(g.path("type").asText())) return g.path("description").asText("");
        }
        return "(not found)";
    }

    static String outcome(Path project) {
        Path v = project.resolve(YARDSTICK_RESULT);
        return Files.isRegularFile(v) ? readString(v) : "none recorded (this run had no external yardstick)";
    }

    static String authored(JsonNode goals) {
        List<String> lines = new ArrayList<>();
        for (JsonNode g : goalNodes(goals)) {
            JsonNode md = g.path("metadata");
            JsonNode crit = md.path("acceptanceCriteria");
            JsonNode binding = md.path("criteriaBinding");
            List<String> added = new ArrayList<>();
            for (int i = 0; i < crit.size(); i++) {
                if ("AUTHORED".equals(binding.path(String.valueOf(i + 1)).asText(null))) added.add(PyText.text(crit.get(i)));
            }
            if (!added.isEmpty()) {
                lines.add("  goal '" + cut(g.get("description"), 120) + "' (" + str(g.get("status")) + "):");
                added.forEach(c -> lines.add("    - " + cut(c, 200)));
            }
        }
        return lines.isEmpty() ? "  (none stamped)" : String.join("\n", lines);
    }

    /** Every object with an id and a description or type, depth first, parents before children. */
    static List<JsonNode> goalNodes(JsonNode x) {
        List<JsonNode> out = new ArrayList<>();
        walk(x, out);
        return out;
    }

    private static void walk(JsonNode x, List<JsonNode> out) {
        if (x.isObject()) {
            if (x.has("id") && (x.has("description") || x.has("type"))) out.add(x);
            x.elements().forEachRemaining(v -> walk(v, out));
        } else if (x.isArray()) {
            x.elements().forEachRemaining(v -> walk(v, out));
        }
    }

    // --- the course ----------------------------------------------------------------------------------------------

    static String course(Path project, List<JsonNode> evs) {
        Map<String, List<JsonNode>> by = new LinkedHashMap<>();
        for (JsonNode e : evs) by.computeIfAbsent(e.path("event").asText("None"), k -> new ArrayList<>()).add(e);
        List<String> parts = new ArrayList<>();

        JsonNode rs = of(by, "run_started").isEmpty() ? MAPPER.createObjectNode() : of(by, "run_started").get(0);
        JsonNode rsPayload = rs.path("payload");
        parts.add("RUN: started " + first(rs.path("timestamp").asText("?").isEmpty() ? "?" : rs.path("timestamp").asText("?"), 19)
                + " " + json(rsPayload.isObject() && rsPayload.size() > 0 ? rsPayload : MAPPER.createObjectNode()));
        List<JsonNode> ends = of(by, "cycle_end");
        JsonNode last = ends.isEmpty() ? null : ends.get(ends.size() - 1);
        parts.add("COUNTS: cycles " + of(by, "cycle_start").size() + ", merges " + of(by, "mutation_merged").size()
                + ", rejections " + of(by, "mutation_rejected").size() + ", closure refusals "
                + of(by, "closure_refused").size() + ", last cycle result "
                + (last == null ? "?" : str(last.path("payload").get("resultState"))) + " at "
                + (last == null ? "?" : hhmm(last)));

        Path report = project.resolve("meta/run-end-report.json");
        if (Files.isRegularFile(report)) parts.add("RUN-END REPORT: " + cut(json(read(report)), 3000));

        List<JsonNode> halts = new ArrayList<>();
        for (String k : List.of("system_paused", "rewind_performed", "guard_violated", "branch_forked", "branch_sealed",
                "branch_adopted")) {
            halts.addAll(of(by, k));
        }
        halts.sort(Comparator.comparing(e -> e.path("timestamp").asText("")));
        if (!halts.isEmpty()) {
            parts.add("PAUSES, REWINDS, GUARDS, BRANCHES:\n" + halts.stream().limit(40)
                    .map(e -> "  " + hhmm(e) + " " + e.path("event").asText() + ": " + cut(json(e.get("payload")), 300))
                    .collect(Collectors.joining("\n")));
        }
        List<JsonNode> dr = of(by, "diagnosis_request");
        if (!dr.isEmpty()) {
            parts.add("DIAGNOSIS REQUESTS:\n" + dr.stream().limit(12)
                    .map(e -> "  " + hhmm(e) + " " + cut(json(e.get("payload")), 500)).collect(Collectors.joining("\n")));
        }
        Path stuck = project.resolve("meta/stuck-ledger.json");
        if (Files.isRegularFile(stuck)) {
            List<String> lines = new ArrayList<>();
            int n = 0;
            for (JsonNode s : read(stuck)) {
                if (n++ >= 15) break;
                List<String> qa = new ArrayList<>();
                for (JsonNode q : s.path("questions")) {
                    qa.add("Q" + str(q.get("rung")) + ": " + cut(q.get("question"), 120) + " -> " + cut(q.get("answer"), 300));
                }
                lines.add("  [" + str(s.get("source")) + ", " + str(s.get("status")) + ", x" + str(s.get("occurrences"))
                        + "] " + cut(s.get("signature"), 300) + (qa.isEmpty() ? "" : "\n     " + String.join(" | ", qa)));
            }
            parts.add("STUCK LEDGER:\n" + String.join("\n", lines));
        }
        Map<String, List<String>> refusals = new LinkedHashMap<>();
        for (JsonNode e : of(by, "closure_refused")) {
            refusals.computeIfAbsent(cut(e.path("payload").get("reason"), 400), k -> new ArrayList<>()).add(hhmm(e));
        }
        if (!refusals.isEmpty()) {
            parts.add("CLOSURE REFUSALS (distinct, count, first-last):\n" + refusals.entrySet().stream()
                    .map(r -> "  x" + r.getValue().size() + " " + r.getValue().get(0) + "-"
                            + r.getValue().get(r.getValue().size() - 1) + ": " + r.getKey())
                    .collect(Collectors.joining("\n")));
        }
        Map<String, Integer> rejections = new LinkedHashMap<>();
        for (JsonNode e : of(by, "mutation_rejected")) rejections.merge(cut(e.path("payload").get("reason"), 350), 1, Integer::sum);
        if (!rejections.isEmpty()) {
            // most_common: by count, ties in the order first seen
            List<Map.Entry<String, Integer>> top = new ArrayList<>(rejections.entrySet());
            top.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            parts.add("MOST FREQUENT REJECTION REASONS:\n" + top.stream().limit(12)
                    .map(r -> "  x" + r.getValue() + ": " + r.getKey()).collect(Collectors.joining("\n")));
        }
        Path inputsFile = project.resolve("meta/inputs.json");
        if (Files.isRegularFile(inputsFile)) {
            JsonNode inp = read(inputsFile);
            List<String> il = new ArrayList<>();
            for (JsonNode i : inp.path("inputs")) {
                il.add("  input " + str(i.get("sequence")) + " " + str(i.get("kind")) + " by " + str(i.get("addedBy")) + ": "
                        + cut(i.get("content"), 200));
            }
            List<String> el = new ArrayList<>();
            for (JsonNode ev : inp.path("events")) {
                List<String> replaced = new ArrayList<>();
                for (JsonNode x : ev.path("replaces")) replaced.add(cut(x, 100));
                el.add("  " + str(ev.get("kind")) + " '" + str(ev.get("subject")) + "': receiving '" + cut(ev.get("receiving"), 120)
                        + "' / other '" + cut(ev.get("other"), 120) + "' -> " + str(ev.get("status")) + " "
                        + str(ev.get("decision")) + " by " + str(ev.get("by")) + ": '" + cut(ev.get("resolution"), 200)
                        + "'; lines retired: " + PyText.list(replaced));
            }
            parts.add("PROJECT INPUTS:\n" + String.join("\n", il) + (el.isEmpty() ? "" : "\nINPUT DECISIONS:\n" + String.join("\n", el)));
        }
        for (Path lp : landings(project)) {
            JsonNode crit = read(lp).path("criteria");
            List<String> cl = new ArrayList<>();
            for (int i = 0; i < Math.min(10, crit.size()); i++) cl.add("  - " + cut(crit.get(i), 200));
            parts.add("LANDING OF A BROUGHT PROJECT: " + crit.size() + " criteria carried into the import's goal:\n"
                    + String.join("\n", cl));
        }
        List<JsonNode> nar = of(by, "cycle_narrated");
        if (!nar.isEmpty()) {
            int step = Math.max(1, nar.size() / 40);
            List<String> nl = new ArrayList<>();
            for (int i = 0; i < nar.size() && nl.size() < 40; i += step) {
                nl.add("  " + hhmm(nar.get(i)) + " " + cut(nar.get(i).path("payload").get("text"), 260));
            }
            parts.add("NARRATOR (what the run told, in order):\n" + String.join("\n", nl));
        }
        String text = String.join("\n\n", parts);
        return text.length() <= BUDGET ? text : text.substring(0, BUDGET) + "\n[evidence cut to fit]";
    }

    // --- reading ---------------------------------------------------------------------------------------------------

    /** The behaviour log: JSON objects one after another, printed or not; reading stops at the first broken one. */
    static List<JsonNode> events(Path log) {
        List<JsonNode> out = new ArrayList<>();
        if (!Files.isRegularFile(log)) return out;
        try (MappingIterator<JsonNode> it = MAPPER.readerFor(JsonNode.class).readValues(log.toFile())) {
            while (it.hasNextValue()) out.add(it.nextValue());
        } catch (IOException | RuntimeException e) {
            // a torn tail (the log is still being written) ends the read, as in the script
        }
        return out;
    }

    private static List<Path> landings(Path project) {
        Path dir = project.resolve("meta/inputs");
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path d : ds) {
                if (Files.isRegularFile(d.resolve("landing.json"))) out.add(d.resolve("landing.json"));
            }
        } catch (IOException ignored) {
            // no landings readable
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static List<JsonNode> of(Map<String, List<JsonNode>> by, String event) {
        return by.getOrDefault(event, List.of());
    }

    private static String hhmm(JsonNode e) {
        String t = e.path("timestamp").asText("");
        return t.length() <= 11 ? "" : t.substring(11, Math.min(19, t.length()));
    }

    private static String first(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n);
    }

    static JsonNode read(Path p) {
        try {
            return Files.isRegularFile(p) ? MAPPER.readTree(p.toFile()) : MissingNode.getInstance();
        } catch (IOException e) {
            return MissingNode.getInstance();
        }
    }

    private static String readString(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
