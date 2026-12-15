package com.walpro.autobuilder.core.carry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * T4-FG rules 4-6: the outcome of a carry-through, decided from the evidence taken on the run's final tree
 * ({@code evidence.json}, written by {@code scripts/carry_conclude.py}) and recorded against the ticket's id -- appended
 * to its body, and a decision in Autobuilder's own record that follows the selection.
 *
 * <p>The ticket is CLOSED only when every one of these holds; any one missing leaves it open, and the note says which:
 * the run changed something; the patch applies to the pinned commit; the full suite passes with it; no case that passed
 * at the pinned commit fails with it; the stated check is a test this step can run, the patch adds at least one test
 * case for it, and every such case passes. Nothing else -- no model, no peak score -- decides it.
 *
 * <p>Closing a ticket is not landing its patch: the patch stays in the attempt's directory, and whether it reaches
 * Autobuilder's own sources is the operator's decision (rule 9). The note says so.
 */
public final class CarryConclusion {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private CarryConclusion() {
    }

    /** What the evidence says; {@code missing} empty = close. */
    public record Outcome(boolean close, List<String> missing, String note) {
    }

    static Outcome decide(JsonNode ev, String attempt) {
        List<String> missing = new ArrayList<>();
        JsonNode patch = ev.path("patch");
        if (ev.has("error")) missing.add(ev.path("error").asText());
        int changed = patch.path("modified").size() + patch.path("added").size() + patch.path("removed").size();
        if (!ev.has("error") && changed == 0) missing.add("the run changed nothing under src/");
        if (changed > 0 && !patch.path("applies_to_pinned").asBoolean(false)) missing.add("the patch does not apply to the pinned commit");
        // The existing tests are the operator's (rule 2): a patch that changes or removes one does not close a ticket.
        // Attempt 2026-11-24_23-25-43 rewrote DiagnosticScanServiceIT, an existing test the copy did not contain.
        List<String> touched = new ArrayList<>();
        for (String kind : List.of("modified", "removed")) {
            patch.path(kind).forEach(f -> { if (f.asText().startsWith("src/test/")) touched.add(f.asText()); });
        }
        if (!touched.isEmpty()) missing.add("the patch changes or removes " + touched.size() + " existing test file(s), first " + touched.get(0));
        JsonNode after = ev.path("suite_patched");
        if (!ev.has("error") && (after.path("exit").asInt(1) != 0 || after.path("fail").asInt(0) > 0 || after.path("cases").asInt(0) == 0)) {
            missing.add("the full suite does not pass with the patch (" + counts(after) + ")");
        }
        JsonNode regressions = ev.path("regressions");
        if (regressions.size() > 0) {
            missing.add(regressions.size() + " case(s) that pass at the pinned commit fail with the patch, first "
                    + regressions.get(0).asText());
        }
        JsonNode check = ev.path("check");
        if (!ev.has("error")) {
            if (!check.path("runnable_here").asBoolean(false)) {
                missing.add("the stated check (" + text(check, "instrument") + ") is not a test this step can run");
            } else if (check.path("cases").asInt(0) == 0) {
                missing.add("the patch adds no test case for the stated check");
            } else if (check.path("failed").size() > 0) {
                missing.add(check.path("failed").size() + " of the added test case(s) fail");
            }
        }
        boolean close = missing.isEmpty();
        StringBuilder n = new StringBuilder("**").append(LocalDate.now()).append(", Autobuilder: carry-through attempt ")
                .append(attempt).append(" -- ").append(close ? "CLOSED" : "LEFT OPEN").append(".** ")
                .append("Graded: ").append(text(ev, "graded_tree")).append(". Pinned commit `")
                .append(shortCommit(text(ev, "pinned"))).append("`, run `").append(text(ev, "run")).append("`");
        if (ev.has("run_terminal")) {
            n.append(" (terminal ").append(text(ev, "run_terminal")).append(", the run's own yardstick on its final tree ")
                    .append(text(ev, "run_yardstick_final_tree")).append(")");
        }
        n.append(". Patch: ").append(patch.path("modified").size()).append(" modified, ").append(patch.path("added").size())
                .append(" added, ").append(patch.path("removed").size()).append(" removed, at `").append(text(patch, "path"))
                .append("`. Full suite at the pinned commit: ").append(counts(ev.path("suite_pinned")))
                .append("; with the patch: ").append(counts(after)).append(". Regressions: ")
                .append(regressions.size() == 0 ? "none" : regressions.size()).append(". Stated check (")
                .append(text(check, "instrument")).append("): ").append(text(check, "stated")).append(" -- ")
                .append(check.path("passed").asInt(0)).append(" of ").append(check.path("cases").asInt(0))
                .append(" added case(s) pass");
        if (check.path("test_classes_added").size() > 0) n.append(" (").append(join(check.path("test_classes_added"))).append(")");
        n.append(".");
        if (!close) n.append(" Not closed because: ").append(String.join("; ", missing)).append(".");
        n.append(" The patch is not applied to Autobuilder's sources; that is the operator's decision.");
        return new Outcome(close, missing, n.toString());
    }

    /** Decides, appends to the ticket, records; returns the decision's id. */
    public static String conclude(Path repo, Path roadmap, Path attemptDir) {
        JsonNode sel;
        JsonNode ev;
        try {
            sel = MAPPER.readTree(attemptDir.resolve(CarrySelection.FILE).toFile());
            ev = MAPPER.readTree(attemptDir.resolve("evidence.json").toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String ticket = text(sel, "ticket");
        String rule = text(sel, "rule");
        String attempt = text(sel, "attempt");
        Outcome o = decide(ev, attempt);
        RoadmapWriter w = new RoadmapWriter(roadmap);
        if (o.close()) w.mark(ticket, 'x', o.note());
        else w.append(ticket, o.note());
        DecisionRecord.Run run = new DecisionRecord.Run("autobuilder", null, OffsetDateTime.now().toString(),
                text(ev, "run"), null);
        DecisionRecord.Entry e = DecisionRecord.besideRoadmap(roadmap).append(run,
                o.close() ? DecisionRecord.Kind.TICKET_CLOSED : DecisionRecord.Kind.TICKET_CHANGED,
                (o.close() ? "Autobuilder closed " + ticket + " after working on it by itself"
                        : "Autobuilder left " + ticket + " open after working on it by itself: " + String.join("; ", o.missing()))
                        + " (attempt " + attempt + ", " + rule + ")", List.of(ticket, rule),
                o.close() ? "closed on the evidence of the final tree" : "left open: " + String.join("; ", o.missing()),
                o.note(), List.of(), new DecisionRecord.Check(o.close() ? "CLOSE" : "LEAVE OPEN", o.missing()), null,
                text(sel, "decision"));
        return e.id();
    }

    private static String counts(JsonNode s) {
        if (s == null || s.isMissingNode()) return "not run";
        return s.path("cases").asInt(0) + " cases, " + s.path("fail").asInt(0) + " failing, " + s.path("skipped").asInt(0)
                + " skipped (exit " + s.path("exit").asInt(-1) + ")";
    }

    private static String join(JsonNode arr) {
        List<String> out = new ArrayList<>();
        arr.forEach(n -> out.add(n.asText()));
        return String.join(", ", out);
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n == null ? null : n.get(f);
        return v == null || v.isNull() ? "-" : v.asText();
    }

    private static String shortCommit(String c) {
        return c.length() > 8 ? c.substring(0, 8) : c;
    }
}
