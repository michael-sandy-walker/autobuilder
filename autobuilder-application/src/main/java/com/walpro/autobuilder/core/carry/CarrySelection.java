package com.walpro.autobuilder.core.carry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import com.walpro.autobuilder.core.roadmap.RoadmapWriter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T4-FG rules 1 and 6: a selection becomes a decision in Autobuilder's own record ({@code TICKET_SELECTED}, numbered by
 * the chosen ticket), a note appended to that ticket naming the decision and the commit, and a file the next steps read
 * ({@code selection.json} in the attempt's directory). A selection that does not hold is recorded too, against the rule
 * ticket, and nothing is appended to any other ticket.
 */
public final class CarrySelection {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    static final String FILE = "selection.json";

    private CarrySelection() {
    }

    /** Records the selection; returns the decision's id. */
    public static String record(TicketSelector.Selection s, PinnedRevision pinned, Path roadmap, String rule,
                                String attempt, Path attemptDir) {
        DecisionRecord.Run run = new DecisionRecord.Run("autobuilder", null, OffsetDateTime.now().toString(), attempt,
                null);
        Map<String, Object> decision = asMap(s, pinned, rule, attempt);
        String json;
        try {
            json = MAPPER.writeValueAsString(decision);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<DecisionRecord.Read> read = new ArrayList<>();
        String text = pinned.show(roadmapRelative(pinned, roadmap));
        for (String id : ids(s)) {
            RoadmapWriter.tickets(text).stream().filter(t -> t.id().equals(id)).findFirst().ifPresent(t ->
                    read.add(new DecisionRecord.Read("roadmap.md@" + pinned.shortCommit(), 0, t.header(), true)));
        }
        DecisionRecord.Check check = new DecisionRecord.Check(s.valid() ? "HOLDS" : "DOES NOT HOLD", s.objections());
        List<String> tickets = s.valid() ? List.of(s.ticket(), rule) : List.of(rule);
        DecisionRecord.Entry e = DecisionRecord.besideRoadmap(roadmap).append(run, DecisionRecord.Kind.TICKET_SELECTED,
                s.valid() ? "Autobuilder chose " + s.ticket() + " to work on by itself (attempt " + attempt + ", " + rule + ")"
                        : "Autobuilder found no ticket it could work on by itself (attempt " + attempt + ", " + rule + ")",
                tickets,
                s.valid() ? "selected " + s.ticket() : "no selection that holds", s.reason(), read, check, null);
        decision.put("decision", e.id());
        try {
            Files.createDirectories(attemptDir);
            Files.writeString(attemptDir.resolve(FILE), MAPPER.writeValueAsString(decision), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        if (s.valid()) {
            new RoadmapWriter(roadmap).append(s.ticket(), "**" + LocalDate.now() + ", Autobuilder: selected for a"
                    + " carry-through (" + rule + "), attempt " + attempt + ", decision `" + e.id() + "`, starting from"
                    + " commit `" + pinned.shortCommit() + "`.** " + (s.reason() == null ? "" : s.reason()));
        }
        return e.id();
    }

    static Map<String, Object> asMap(TicketSelector.Selection s, PinnedRevision pinned, String rule, String attempt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("attempt", attempt);
        m.put("rule", rule);
        m.put("pinned", pinned.commit());
        m.put("ticket", s.ticket());
        m.put("valid", s.valid());
        m.put("reason", s.reason());
        List<Map<String, String>> passed = new ArrayList<>();
        for (TicketSelector.Passed p : s.passedOver()) {
            Map<String, String> pm = new LinkedHashMap<>();
            pm.put("ticket", p.ticket());
            pm.put("reason", p.reason());
            passed.add(pm);
        }
        m.put("passed_over", passed);
        m.put("files", s.files());
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("instrument", s.instrument());
        check.put("what", s.what());
        check.put("tree", s.tree());
        check.put("data", s.data());
        m.put("acceptance_check", check);
        m.put("read", s.read());
        m.put("objections", s.objections());
        return m;
    }

    private static List<String> ids(TicketSelector.Selection s) {
        List<String> ids = new ArrayList<>();
        if (s.ticket() != null) ids.add(s.ticket());
        for (TicketSelector.Passed p : s.passedOver()) if (p.ticket() != null) ids.add(p.ticket());
        return ids;
    }

    /** The roadmap's path inside the repository, as git names it. */
    static String roadmapRelative(PinnedRevision pinned, Path roadmap) {
        return pinned.repo().toAbsolutePath().normalize().relativize(roadmap.toAbsolutePath().normalize()).toString()
                .replace('\\', '/');
    }
}
