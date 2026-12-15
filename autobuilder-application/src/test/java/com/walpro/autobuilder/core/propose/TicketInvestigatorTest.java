package com.walpro.autobuilder.core.propose;

import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.port.ChatResponse;
import com.walpro.autobuilder.port.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.investigate.LogInvestigator;
/**
 * T4-FE: a draft is investigated before it becomes a ticket -- the roadmap's bodies searched for its evidence, the
 * answer's paths, quotes and ticket ids looked up, and what does not hold either corrected or left a proposal.
 */
class TicketInvestigatorTest {

    private static final String ROADMAP = """
            ## Tier 3

            - [x] **T3-CA: a type that carries NO annotation at all is invisible to the odd-one-out rule** (`analysis/structure/WiringFactsAnalyzer`)
              - `BookRepository` is a plain class with no annotation; `BookService` takes it as a constructor parameter.
            - [ ] **T3-ZZ: an open one about BookService**
              - nothing more
            - [x] **T3-YY: unrelated**
              - GoalPlannerService did something
            - [x] **T3-YA: unrelated too**
              - other words
            - [x] **T3-YB: unrelated three**
              - more words
            - [x] **T3-YC: unrelated four**
              - and more
            """;
    private static final String DRAFT = """
            {"title": "the loop ignores the in-memory requirement", "observed": "required a bean of type 'com.example.BookRepository' that could not be found -- BookService constructor", "suspected_cause": "likely missing annotation"}
            """;

    private final LLMClient llm = mock(LLMClient.class);

    private void replies(String... texts) {
        List<ResponseEntity<ChatResponse>> rs = new ArrayList<>();
        for (String t : texts) {
            ChatResponse r = new ChatResponse();
            ChatResponse.Choice c = new ChatResponse.Choice();
            c.setMessage(new Message("assistant", t));
            r.setChoices(List.of(c));
            rs.add(ResponseEntity.ok(r));
        }
        when(llm.ask(anyList())).thenReturn(rs.get(0), rs.subList(1, rs.size()).toArray(ResponseEntity[]::new));
    }

    private TicketInvestigator.Sources sources(Path dir) throws Exception {
        Path src = dir.resolve("src");
        Files.createDirectories(src.resolve("com/walpro/autobuilder/analysis/structure"));
        Files.writeString(src.resolve("com/walpro/autobuilder/analysis/structure/WiringFactsAnalyzer.java"),
                "class WiringFactsAnalyzer {\n  // a type with no same-package peer has no norm\n  void collectUnregisteredInjectedTypes() {}\n}\n");
        Path roadmap = Files.writeString(dir.resolve("roadmap.md"), ROADMAP);
        Path memory = Files.writeString(dir.resolve("MEMORY.md"), "- `project_capability_outruns_routing.md`: unreached, not unbuilt\n");
        return new TicketInvestigator.Sources(Map.of("autobuilder.log", List.of("14:30 boot gate result=BLOCKED")), src,
                roadmap, memory);
    }

    private static final String GOOD = """
            #Answer
            OUTCOME: RECURRENCE T3-CA
            TITLE: the unregistered injected type is not repaired when it has no same-package peer
            WHERE: com/walpro/autobuilder/analysis/structure/WiringFactsAnalyzer.java
            CAUSE: the rule takes its norm from same-package peers; BookRepository had none
            RESTS ON:
            - WiringFactsAnalyzer.java 2: "// a type with no same-package peer has no norm"
            - autobuilder.log 1: "boot gate result=BLOCKED"
            RELATED: T3-CA the same defect, closed; T3-ZZ mentions BookService
            DECISIONS: project_capability_outruns_routing.md -- unreached, not unbuilt
            FIX: take the norm from the injection site when no peer exists
            INSTRUMENT: replay the run's final tree: the repair fires and the jar boots
            DOD: the run's tree boots after the repair; a type never injected stays untouched
            """;

    @Test
    void theRoadmapBodiesAreSearchedForTheDraftsOwnEvidence_notOnlyTheTitles() {
        var tickets = TicketInvestigator.tickets(List.of(ROADMAP.split("\n")));
        assertThat(tickets).extracting(TicketInvestigator.Ticket::id)
                .containsExactly("T3-CA", "T3-ZZ", "T3-YY", "T3-YA", "T3-YB", "T3-YC");
        assertThat(TicketInvestigator.tokens(DRAFT)).contains("BookRepository", "BookService");

        var found = TicketInvestigator.search(DRAFT, tickets);

        assertThat(found).extracting(c -> c.ticket().id()).containsExactly("T3-CA", "T3-ZZ");
        assertThat(found.get(0).matched()).contains("BookRepository", "BookService");
    }

    @Test
    void aPathIsReadAsModelsAndTheRoadmapWriteIt() {
        assertThat(TicketInvestigator.path("`analysis/structure/WiringFactsAnalyzer`")).isEqualTo("analysis/structure/WiringFactsAnalyzer.java");
        assertThat(TicketInvestigator.path("core/build/BootGate.java#check")).isEqualTo("core/build/BootGate.java");
        assertThat(TicketInvestigator.path("WiringFactsAnalyzer.collectPeerAnnotationOutliers()")).isEqualTo("WiringFactsAnalyzer.java");
        assertThat(TicketInvestigator.path("scripts/preflight.sh")).isEqualTo("scripts/preflight.sh");
        assertThat(TicketInvestigator.path("the boot gate")).isNull();
        var p = TicketInvestigator.parse("WHERE: `analysis/structure/WiringFactsAnalyzer` (collectUnregisteredInjectedTypes, collectPeerAnnotationOutliers), core/build/InjectedTypeRegistrationRepair");
        assertThat(p.where()).containsExactly("analysis/structure/WiringFactsAnalyzer.java", "core/build/InjectedTypeRegistrationRepair.java");
    }

    @Test
    void aWellFoundedAnswerIsTaken_withItsCandidatesInTheQuestion(@TempDir Path dir) throws Exception {
        replies(GOOD);

        var f = new TicketInvestigator(new LogInvestigator(llm)).investigate(DRAFT, sources(dir));

        assertThat(f.outcome()).isEqualTo(TicketInvestigator.Outcome.RECURRENCE);
        assertThat(f.ticket()).isEqualTo("T3-CA");
        assertThat(f.where()).containsExactly("com/walpro/autobuilder/analysis/structure/WiringFactsAnalyzer.java");
        assertThat(f.restsOn()).allSatisfy(c -> assertThat(c.holds()).isTrue());
        assertThat(f.objections()).isEmpty();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(llm, atLeastOnce()).ask(sent.capture());
        assertThat(sent.getAllValues().get(0).get(1).getContent())
                .contains("T3-CA [built]", "mentions BookRepository", "AUTOBUILDER'S OWN SOURCE CODE", "OUTCOME: FILE");
    }

    @Test
    void aPathThatDoesNotExist_aQuoteThatIsNotThere_andAnUnknownTicketGoBack_andWhatStillFailsStaysAProposal(
            @TempDir Path dir) throws Exception {
        String bad = GOOD.replace("WiringFactsAnalyzer.java\n", "Invented.java\n")
                .replace("RELATED: T3-CA", "RELATED: T9-NOPE; T3-CA")
                .replace("\"// a type with no same-package peer has no norm\"", "\"this line was made up entirely\"");
        replies(bad, bad, bad);

        var f = new TicketInvestigator(new LogInvestigator(llm)).investigate(DRAFT, sources(dir));

        assertThat(f.outcome()).isEqualTo(TicketInvestigator.Outcome.PROPOSAL);
        assertThat(f.reason()).startsWith("what the investigation cited does not hold");
        assertThat(f.objections()).hasSize(TicketInvestigator.MAX_OBJECTIONS).first().asString()
                .contains("no source file com/walpro/autobuilder/analysis/structure/Invented.java",
                        "\"this line was made up entirely\" is not in WiringFactsAnalyzer.java", "T9-NOPE, which the roadmap does not have");
    }

    @Test
    void appendNeedsAnOpenTicket_aRecurrenceAClosedOne_andNoFieldMayBeEmpty() {
        var lookup = new DraftChecker.Sources(Map.of(), null, null, null);
        var tickets = Map.of("T3-CA", new TicketInvestigator.Ticket("T3-CA", 'x', "t", ""),
                "T3-ZZ", new TicketInvestigator.Ticket("T3-ZZ", ' ', "t", ""));
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("OUTCOME: APPEND T3-CA"), lookup, tickets))
                .contains("T3-CA is closed", "CAUSE is empty", "WHERE names no source path", "RESTS ON is empty");
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("OUTCOME: RECURRENCE T3-ZZ"), lookup, tickets))
                .contains("T3-ZZ is open, not closed: its fault is still its own -- APPEND to it");
        // field 2026-11-22: a deferred ticket set its fault aside, it did not fix it -- evidence is appended, no recurrence
        var deferred = Map.of("T2-FF", new TicketInvestigator.Ticket("T2-FF", '>', "t", ""));
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("OUTCOME: RECURRENCE T2-FF"), lookup, deferred))
                .contains("T2-FF is deferred, not closed");
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("OUTCOME: APPEND T2-FF"), lookup, deferred))
                .doesNotContain("T2-FF is");
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("OUTCOME: PROPOSAL\nREASON: x"), lookup, tickets))
                .isNull();
        assertThat(TicketInvestigator.objection(TicketInvestigator.parse("nothing"), lookup, tickets)).contains("no OUTCOME");
    }

    @Test
    void aProposalSaysWhy(@TempDir Path dir) throws Exception {
        replies("#Answer\nOUTCOME: PROPOSAL\nREASON: the code that decides this could not be found");

        var f = new TicketInvestigator(new LogInvestigator(llm)).investigate(DRAFT, sources(dir));

        assertThat(f.outcome()).isEqualTo(TicketInvestigator.Outcome.PROPOSAL);
        assertThat(f.reason()).isEqualTo("the code that decides this could not be found");
    }
}
