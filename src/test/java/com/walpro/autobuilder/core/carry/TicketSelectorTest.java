package com.walpro.autobuilder.core.carry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.client.dto.ChatResponse;
import com.walpro.autobuilder.core.decisions.DecisionRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T4-FG rules 1 and 3: the choice is read at a commit, checked structurally, recorded, and traced on the ticket. */
class TicketSelectorTest {

    private static final String ROADMAP = """
            # Roadmap

            ## Tier 1 — Correctness

            - [~] **T1-AA: a scan reports a missing evaluation** (`Scan`) -- **filed**
              - **DoD:** a test.
            - [ ] **T1-AB: a merge keeps the wrong side** -- **filed**
              - **DoD:** a replay.
            - [x] **T1-AC: done long ago** -- **filed**

            ## Tier 4 — Capabilities

            - [ ] **T4-ZZ: carry one ticket through** -- **filed**
              - **The rule:** pick from T1-AA and T1-AB.
            """;

    @TempDir
    Path repo;
    private PinnedRevision pinned;

    @BeforeEach
    void commit() throws Exception {
        Files.createDirectories(repo.resolve(".claude-memory"));
        Files.writeString(repo.resolve(".claude-memory/roadmap.md"), ROADMAP);
        Files.createDirectories(repo.resolve("src/main/java/x"));
        Files.writeString(repo.resolve("src/main/java/x/Scan.java"), "class Scan {}\n");
        PinnedRevision.git(repo, "init", "-q");
        PinnedRevision.git(repo, "add", ".");
        PinnedRevision.git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "base");
        pinned = PinnedRevision.of(repo, "HEAD");
        // a recorded run tree: on disk, never committed (T4-FI)
        Files.createDirectories(repo.resolve("data/run-1/archive/cycle-1"));
        Files.writeString(repo.resolve("data/run-1/archive/cycle-1/pom.xml"), "<project/>\n");
    }

    private static ResponseEntity<ChatResponse> answer(String text) {
        ChatResponse r = mock(ChatResponse.class);
        when(r.getFirstContent()).thenReturn(text);
        return ResponseEntity.ok(r);
    }

    private static final String GOOD = """
            {"ticket": "T1-AA", "reason": "its DoD is a test",
             "passed_over": [{"ticket": "T1-AB", "reason": "needs a design call first"}],
             "files": ["src/main/java/x/Scan.java"],
             "acceptance_check": {"instrument": "test", "what": "no match inside the cycle", "tree": "the final tree",
                                  "data": ["data/run-1/archive/cycle-1/"]}}
            """;

    @Test
    void aChoiceThatHolds_isRecordedNumberedByTheTicketAndTracedOnIt() throws Exception {
        LLMClient llm = mock(LLMClient.class);
        List<String> prompts = new ArrayList<>();
        when(llm.ask(anyList())).thenAnswer(inv -> {
            List<?> conv = inv.getArgument(0);
            prompts.add(conv.get(0).toString());
            return prompts.size() == 1 ? answer("{\"read\": [\"T1-AA\", \"T1-AB\", \"T1-AC\"]}") : answer(GOOD);
        });

        TicketSelector.Selection s = new TicketSelector(llm).select(pinned, ".claude-memory/roadmap.md", "T4-ZZ");

        assertThat(s.valid()).isTrue();
        assertThat(s.read()).as("only open tickets can be read").containsExactly("T1-AA", "T1-AB");
        assertThat(prompts.get(0)).contains("T1-AA [in progress]", "T1-AB [open]", "pick from T1-AA and T1-AB")
                .doesNotContain("T1-AC").doesNotContain("T4-ZZ [open]");
        assertThat(prompts.get(1)).contains("**DoD:** a replay.")
                .contains("=== AUTOBUILDER'S SOURCE FILES THESE TICKETS NAME, AS PATHS AT THAT COMMIT ===\nsrc/main/java/x/Scan.java");

        Path dir = repo.resolve("attempt");
        String id = CarrySelection.record(s, pinned, repo.resolve(".claude-memory/roadmap.md"), "T4-ZZ",
                "2026-11-23_10-00-00", dir);

        assertThat(id).isEqualTo("T1-AA#1");
        DecisionRecord.Entry e = DecisionRecord.besideRoadmap(repo.resolve(".claude-memory/roadmap.md")).entries().get(0);
        assertThat(e.kind()).isEqualTo(DecisionRecord.Kind.TICKET_SELECTED);
        assertThat(e.tickets()).containsExactly("T1-AA", "T4-ZZ");
        assertThat(e.checker().outcome()).isEqualTo("HOLDS");
        JsonNode file = new ObjectMapper().readTree(dir.resolve("selection.json").toFile());
        assertThat(file.path("pinned").asText()).isEqualTo(pinned.commit());
        assertThat(file.path("decision").asText()).isEqualTo("T1-AA#1");
        assertThat(file.path("acceptance_check").path("data").get(0).asText()).isEqualTo("data/run-1/archive/cycle-1");
        assertThat(prompts.get(1)).contains("the files or folders of the repository OUTSIDE src/ that the check reads");
        assertThat(Files.readString(repo.resolve(".claude-memory/roadmap.md")))
                .contains("  - **" + java.time.LocalDate.now() + ", Autobuilder: selected for a carry-through (T4-ZZ),"
                        + " attempt 2026-11-23_10-00-00, decision `T1-AA#1`, starting from commit `" + pinned.shortCommit());
    }

    @Test
    void aClosedTicket_aMissingFile_andNoCheck_doNotHold_andTheModelIsToldOnce() {
        LLMClient llm = mock(LLMClient.class);
        List<String> prompts = new ArrayList<>();
        String bad = """
                {"ticket": "T1-AC", "reason": "easy", "passed_over": [{"ticket": "T9-XX", "reason": "?"}],
                 "files": ["src/main/java/x/Gone.java", "pom.xml"],
                 "acceptance_check": {"data": ["data/run-2/archive", "src/main/java/x", "../elsewhere", "/etc"]}}
                """;
        when(llm.ask(anyList())).thenAnswer(inv -> {
            List<?> conv = inv.getArgument(0);
            prompts.add(conv.get(0).toString());
            return prompts.size() == 1 ? answer("{\"read\": []}") : answer(bad);
        });

        TicketSelector.Selection s = new TicketSelector(llm).select(pinned, ".claude-memory/roadmap.md", "T4-ZZ");

        assertThat(s.valid()).isFalse();
        assertThat(s.objections()).contains("T1-AC is not open at that commit",
                "a ticket passed over, T9-XX, is not on the roadmap",
                "src/main/java/x/Gone.java does not exist at that commit",
                "pom.xml is not under src/main/java or src/test/java",
                "no check was named that will show the ticket done",
                "data path data/run-2/archive does not exist in the repository",
                "data path src/main/java/x is under src/, which the copy holds already: name it under files instead",
                "data path ../elsewhere is not a path inside the repository",
                "data path /etc is not a path inside the repository");
        assertThat(prompts).hasSize(3);
        assertThat(prompts.get(2)).contains("Your previous answer did not hold: T1-AC is not open at that commit");
    }

    @Test
    void theSourcesTheTicketsName_areGivenAsThePathsTheCommitHolds_andAWrongPathIsAnsweredWithTheRightOne() {
        assertThat(TicketSelector.namedSources(pinned, "the fix is in `core/Scan` and Missing"))
                .containsExactly("src/main/java/x/Scan.java");
        TicketSelector.Selection s = TicketSelector.check(TicketSelector.parse(
                GOOD.replace("src/main/java/x/Scan.java", "src/main/java/com/x/Scan.java"), List.of()), pinned, ROADMAP, "T4-ZZ");
        assertThat(s.objections()).containsExactly(
                "src/main/java/com/x/Scan.java does not exist at that commit (it has src/main/java/x/Scan.java)");
    }

    @Test
    void theRuleTicketItselfIsNotOnTheListToChooseFrom() {
        TicketSelector.Selection s = TicketSelector.check(TicketSelector.parse(GOOD.replace("T1-AA", "T4-ZZ"),
                List.of()), pinned, ROADMAP, "T4-ZZ");
        assertThat(s.objections()).contains("the rule ticket itself cannot be the one carried through");
    }

    @Test
    void aLongBodyKeepsItsHeadAndItsLatestEntries() {
        String body = "- [ ] **T1-ZZ: long** -- x\n  - " + "a".repeat(TicketSelector.HEAD + 10) + "\n  - "
                + "b".repeat(TicketSelector.TAIL + 10) + "\n  - the latest entry";
        String out = TicketSelector.bodies(body, List.of("T1-ZZ"));
        assertThat(out).startsWith("- [ ] **T1-ZZ: long**").endsWith("the latest entry").contains("characters of later entries left out");
    }
}
