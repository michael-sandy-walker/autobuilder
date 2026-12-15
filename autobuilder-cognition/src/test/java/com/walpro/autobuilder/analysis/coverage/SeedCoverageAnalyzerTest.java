package com.walpro.autobuilder.analysis.coverage;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.analysis.SeedCoverageReadout;
class SeedCoverageAnalyzerTest {

    private final SeedCoverageAnalyzer analyzer = new SeedCoverageAnalyzer();

    /**
     * The real seed. Kept verbatim so the coverage findings pinned below are the ones a live run
     * produces, not the ones an invented specification would ([[feedback-llm-probe-realistic-context]]).
     */
    private static final String REAL_SEED = """
            Evolve the Java 21 Spring Boot application into a library book-lending REST API with three resource types.

            Books: POST /books (create; title required, max 120 chars; isbn required, must match \\d{13}), GET /books (list all),
            GET /books/{id} (single; 404 if absent).

            Members: POST /members (create; name required; email required, must be unique — 409 on duplicate), GET /members/{id}
            (404 if absent).

            Loans: POST /loans (lend a book; body contains bookId and memberId; 404 if either not found; 409 if book is already
            on loan; a member may hold at most 3 active loans — 422 if exceeded), POST /loans/{id}/return (mark returned; 404 if
            loan absent; 409 if already returned), GET /loans?memberId={id} (list all loans for a member, active and returned).

            All data stored in in-memory collections (no database). Invalid input returns HTTP 400 with JSON body {"message":
            "<reason>"}. Business-rule violations use the codes above with the same JSON shape.
            """;

    private static GoalEntity goal(String description, GoalStatus status, String... criteria) {
        GoalEntity g = new GoalEntity();
        g.setDescription(description);
        g.setStatus(status);
        Map<String, Object> meta = new HashMap<>();
        if (criteria.length > 0) meta.put("acceptanceCriteria", List.of((Object[]) criteria));
        g.setMetadata(meta);
        return g;
    }

    /**
     * The plan shape the frozen run {@code 2026-07-30_08-00-00} actually ended with: endpoints
     * named, the stated rules around them mostly not.
     */
    private static List<GoalEntity> realisticPlan() {
        List<GoalEntity> goals = new ArrayList<>();
        goals.add(goal("Implement the Book domain model with id, title, isbn fields", GoalStatus.COMPLETED));
        goals.add(goal("Implement POST /books returning 201 with the created book", GoalStatus.SUBSUMED));
        goals.add(goal("Implement GET /books returning list of all books", GoalStatus.SUBSUMED));
        goals.add(goal("Implement GET /books/{id} returning single book", GoalStatus.COMPLETED));
        goals.add(goal("Implement GET /members/{id} endpoint", GoalStatus.ACTIVE));
        goals.add(goal("Create the LoanController class with endpoints for POST /loans, "
                + "POST /loans/{id}/return, and GET /loans", GoalStatus.ACTIVE));
        goals.add(goal("The endpoint returns HTTP 404 when POST /loans has non-existent bookId",
                GoalStatus.SUBSUMED));
        goals.add(goal("The endpoint returns HTTP 409 when POST /loans attempts to loan an already-loaned book",
                GoalStatus.ACTIVE));
        goals.add(goal("Implement a runnable application entry point", GoalStatus.COMPLETED));
        return goals;
    }

    private static boolean reports(List<SeedCoverageReadout.Finding> findings, String fragment) {
        return findings.stream().anyMatch(f -> f.clause().contains(fragment));
    }

    @Test
    void reports_the_requirements_that_failed_in_every_frozen_run() {
        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, realisticPlan());

        // Smoke checks [14]/[15] — POST /loans with an unknown book or member must answer 404.
        // Failed in all three frozen runs; no work item states the rule.
        assertThat(reports(readout.unclaimed(), "404 if either not found")).isTrue();
        // Smoke check [19] — the fourth concurrent loan must answer 422. Same story.
        assertThat(reports(readout.unclaimed(), "at most 3 active loans")).isTrue();
    }

    @Test
    void names_the_absent_terms_so_a_reader_can_see_why_a_clause_was_selected() {
        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, realisticPlan());

        SeedCoverageReadout.Finding uniqueEmail = readout.unclaimed().stream()
                .filter(f -> f.clause().contains("must be unique"))
                .findFirst().orElseThrow();
        assertThat(uniqueEmail.missingTerms()).contains("email", "unique", "duplicate");
    }

    @Test
    void a_clause_the_plan_articulates_is_not_reported_as_unclaimed() {
        List<GoalEntity> plan = realisticPlan();
        plan.add(goal("Validate that isbn is required and must match the \\d{13} pattern", GoalStatus.ACTIVE));

        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, plan);

        assertThat(reports(readout.unclaimed(), "must match")).isFalse();
    }

    @Test
    void an_articulated_clause_with_no_criterion_behind_it_is_reported_as_unprovable() {
        List<GoalEntity> plan = realisticPlan();
        // Every term of the "409 if already returned" clause is now in a description, but nothing
        // declares a criterion that would prove it.
        // T6-S: describes the whole clause, for the reason given on the sibling test below.
        plan.add(goal("Return 409 if the loan was already returned or 404 when the loan is absent, "
                + "marking it returned, and support GET /loans?memberId={id} "
                + "listing all loans for a member, active and returned", GoalStatus.ACTIVE));

        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, plan);

        assertThat(reports(readout.unclaimed(), "already returned")).isFalse();
        assertThat(reports(readout.unprovable(), "already returned")).isTrue();
    }

    @Test
    void a_criterion_covering_the_clause_clears_it_from_both_sections() {
        // T6-S: the criteria now have to cover the WHOLE clause, because the clause is now whole.
        // The return endpoint's parenthetical states three obligations — "mark returned; 404 if
        // loan absent; 409 if already returned" — and before bracket-aware splitting the analyzer
        // cut it at those semicolons, so a criterion mentioning only the 409 cleared a clause that
        // was only ever about the 409. It passed on a fragment. The capability under test is
        // unchanged: criteria that cover a clause clear it from both sections.
        List<GoalEntity> plan = realisticPlan();
        plan.add(goal("Return 409 if the loan was already returned, and support GET /loans?memberId={id} "
                        + "listing all loans for a member, active and returned", GoalStatus.ACTIVE,
                "POST /loans/{id}/return marks the loan returned and answers 409 when it was "
                        + "already returned, or 404 when the loan is absent",
                "GET /loans?memberId={id} lists all active and returned loans for that member"));

        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, plan);

        assertThat(reports(readout.unclaimed(), "already returned")).isFalse();
        assertThat(reports(readout.unprovable(), "already returned")).isFalse();
    }

    @Test
    void terminal_goals_count_as_articulating_their_clause() {
        // A requirement addressed by work that has since been given up is still articulated by the
        // plan; reporting it as unclaimed would re-propose abandoned work every interval.
        List<GoalEntity> plan = realisticPlan();
        assertThat(reports(analyzer.analyze(REAL_SEED, plan).unclaimed(), "must match")).isTrue();

        plan.add(goal("Validate that isbn is required and must match the \\d{13} pattern",
                GoalStatus.GIVEN_UP));

        assertThat(reports(analyzer.analyze(REAL_SEED, plan).unclaimed(), "must match")).isFalse();
    }

    @Test
    void findings_are_stable_across_repeated_analysis_of_the_same_state() {
        // The readout reaches prompts and may reach work items; a finding whose text moves between
        // firings defeats every dedup layer that keys on it (run 2026-07-30_04-56-38 minted twins
        // from a finding carrying a timestamp, a pid and an ephemeral port).
        SeedCoverageReadout first = analyzer.analyze(REAL_SEED, realisticPlan());
        SeedCoverageReadout second = analyzer.analyze(REAL_SEED, realisticPlan());

        assertThat(second.unclaimed()).isEqualTo(first.unclaimed());
        assertThat(second.unprovable()).isEqualTo(first.unprovable());
    }

    @Test
    void ordering_of_the_plan_does_not_change_the_findings() {
        List<GoalEntity> forward = realisticPlan();
        List<GoalEntity> reversed = new ArrayList<>(forward);
        java.util.Collections.reverse(reversed);

        assertThat(analyzer.analyze(REAL_SEED, reversed).unclaimed())
                .isEqualTo(analyzer.analyze(REAL_SEED, forward).unclaimed());
    }

    @Test
    void the_root_goal_restating_the_specification_does_not_cover_it() {
        // getAllGoals() returns the root alongside the subgoals, and the root's description IS the
        // seed. Counting it put every seed term in the plan vocabulary by construction, so the
        // first field firing reported 0 unclaimed against a tree holding only the root — a check
        // that would have answered "no drift" forever while looking healthy in the log.
        List<GoalEntity> withRoot = new ArrayList<>();
        withRoot.add(goal(REAL_SEED, GoalStatus.ACTIVE));
        withRoot.addAll(realisticPlan());

        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, withRoot);

        assertThat(reports(readout.unclaimed(), "404 if either not found")).isTrue();
        assertThat(reports(readout.unclaimed(), "at most 3 active loans")).isTrue();
    }

    @Test
    void a_plan_that_is_only_the_specification_restated_yields_no_opinion() {
        // Nothing but the root: there is no plan to compare against, and reporting "fully covered"
        // would be the same false reassurance in its purest form.
        assertThat(analyzer.analyze(REAL_SEED, List.of(goal(REAL_SEED, GoalStatus.ACTIVE))).isEmpty())
                .isTrue();
    }

    @Test
    void survives_the_json_round_trip_the_cycle_context_puts_it_through() throws Exception {
        // The readout rides on CycleContextData, which is written to each cycle's meta.json and
        // read back. A getter-shaped accessor is serialized as a property the canonical
        // constructor has no parameter for: isEmpty() became "empty" and every read-back failed.
        // 38 mutation_meta_persist_failed events on the first live run that carried it.
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        SeedCoverageReadout original = analyzer.analyze(REAL_SEED, realisticPlan());

        String json = mapper.writeValueAsString(original);
        SeedCoverageReadout restored = mapper.readValue(json, SeedCoverageReadout.class);

        assertThat(json).doesNotContain("\"empty\"");
        assertThat(restored).isEqualTo(original);
    }

    @Test
    void holds_no_opinion_when_there_is_nothing_to_compare() {
        assertThat(analyzer.analyze(null, realisticPlan()).isEmpty()).isTrue();
        assertThat(analyzer.analyze("   ", realisticPlan()).isEmpty()).isTrue();
        assertThat(analyzer.analyze(REAL_SEED, List.of()).isEmpty()).isTrue();
        assertThat(analyzer.analyze(REAL_SEED, null).isEmpty()).isTrue();
        // A plan whose goals carry no description at all cannot ground a comparison.
        assertThat(analyzer.analyze(REAL_SEED, List.of(new GoalEntity())).isEmpty()).isTrue();
    }

    @Test
    void a_specification_it_cannot_split_into_clauses_yields_no_opinion() {
        assertThat(analyzer.analyze("Do it.", realisticPlan()).isEmpty()).isTrue();
    }

    @Test
    void carries_no_domain_vocabulary_of_its_own() {
        // A specification from an unrelated domain must produce findings in ITS words — the check
        // holds no opinion about endpoints, status codes or resources.
        String seed = "Build a command line tool that reads a CSV file and writes a sorted TSV file. "
                + "Rows with a malformed timestamp are skipped and counted. "
                + "The exit status is 2 when any row was skipped.";
        List<GoalEntity> plan = List.of(
                goal("Implement reading of the CSV file", GoalStatus.ACTIVE),
                goal("Implement writing the sorted TSV file", GoalStatus.ACTIVE));

        SeedCoverageReadout readout = analyzer.analyze(seed, plan);

        assertThat(reports(readout.unclaimed(), "malformed timestamp")).isTrue();
        assertThat(reports(readout.unclaimed(), "exit status")).isTrue();
    }

    @Test
    void reports_every_finding_and_leaves_the_budget_to_the_consumer() {
        // Capping the analyzer at eight removed one of the two always-failing requirements, in a
        // different run each time. It reports what it found; SeedCoverageBlock pays for the prompt.
        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, realisticPlan());

        assertThat(reports(readout.unclaimed(), "404 if either not found")).isTrue();
        assertThat(reports(readout.unclaimed(), "at most 3 active loans")).isTrue();
        // T6-S: was "> 8", which counted FRAGMENTS. Bracket-aware splitting yields whole clauses,
        // so the same seed reports fewer of them and the magic number stopped meaning anything.
        // What the test is actually for is that nothing truncates the readout, so it asserts
        // against the analyzer's own ceiling instead of a number that tracked the old defect.
        assertThat(readout.unclaimed().size()).isLessThan(40);
        assertThat(readout.unclaimed()).isNotEmpty();
    }

    @Test
    void orders_findings_by_how_far_the_plan_already_engages_with_the_clause() {
        // A half-articulated requirement outranks framing prose the plan will never mirror, so a
        // consumer that must truncate drops the least useful line first.
        SeedCoverageReadout readout = analyzer.analyze(REAL_SEED, realisticPlan());

        List<String> clauses = readout.unclaimed().stream()
                .map(SeedCoverageReadout.Finding::clause).toList();
        int framing = indexOfContaining(clauses, "Evolve the Java");
        int notFound = indexOfContaining(clauses, "404 if either not found");
        assertThat(notFound).isLessThan(framing);
    }

    private static int indexOfContaining(List<String> clauses, String fragment) {
        for (int i = 0; i < clauses.size(); i++) {
            if (clauses.get(i).contains(fragment)) return i;
        }
        throw new AssertionError("no clause containing: " + fragment);
    }

    // ── claim-matching: proportional, not all-terms ─────────────────────────

    /**
     * Hand-verified against run 2026-08-28_20-37-30, which reported 17 of 19 clauses unclaimed
     * while its goal tree contained "Implement POST /books endpoint", "Implement GET /books
     * endpoint" and "Implement GET /books/{id} endpoint" verbatim. Requiring EVERY term meant a
     * clause was condemned for spec detail no work item restates. Replaying that run's own
     * GoalStack takes it from 17 unclaimed to 5, and those 5 are genuinely absent — that plan was
     * entirely Book-focused, so members, loans and the business-rule codes really had no subgoal.
     */
    @Test
    void aClauseThePlanEngagesIsClaimed_evenWhenSomeTermsAreNotRestated() {
        String seed = "The service must expose POST /books to create a book and return it.";
        List<GoalEntity> plan = List.of(
                goal("Implement POST /books to create a book and return the created book",
                        GoalStatus.COMPLETED));

        assertThat(analyzer.analyze(seed, plan).unclaimed())
                .as("the plan articulates this clause; a missing term or two is not non-coverage")
                .isEmpty();
    }

    @Test
    void aClauseThePlanBarelyTouchesIsStillUnclaimed() {
        // The other direction must survive: a Book-only plan says nothing about members, and that
        // is exactly the finding the readout exists to make.
        String seed = "The service must expose POST /members to register a member with a unique email.";
        List<GoalEntity> bookOnlyPlan = List.of(
                goal("Implement POST /books to create a book and return the created book",
                        GoalStatus.COMPLETED));

        assertThat(analyzer.analyze(seed, bookOnlyPlan).unclaimed()).isNotEmpty();
    }

    @Test
    void aClaimedClauseWithNoProvingCriterionSurfacesAsUnprovable() {
        // Only reachable once claim-matching works: under the all-terms rule the clause was
        // condemned unclaimed first, so the second signal could never fire. The archived run shows
        // the same shift — 0 unprovable before, 10 after.
        String seed = "The service must expose POST /books to create a book and return it.";
        List<GoalEntity> plan = List.of(
                goal("Implement POST /books to create a book and return the created book",
                        GoalStatus.COMPLETED));

        var readout = analyzer.analyze(seed, plan);

        assertThat(readout.unclaimed()).isEmpty();
        assertThat(readout.unprovable()).as("claimed by the plan, proved by no criterion").isNotEmpty();
    }
}
