package com.walpro.autobuilder.analysis.structure;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.analysis.structure.Endpoint;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class EndpointSurfaceQueryTest {

    private final EndpointSurfaceQuery query = new EndpointSurfaceQuery();

    private static final String SPEC = """
            Build a library REST service.
            Endpoints: POST /books creates a book, GET /books lists, GET /books/{id} fetches one.
            POST /loans creates a loan; POST /loans/{id}/return returns it.
            GET /loans?memberId=42 lists a member's loans.
            """;

    private static final String BOOK_CONTROLLER = """
            package a;
            import org.springframework.web.bind.annotation.*;
            @RestController
            @RequestMapping("/books")
            public class BookController {
                @PostMapping
                public String create(@RequestBody String b) { return b; }
                @GetMapping
                public String list() { return "[]"; }
                @GetMapping("/{id}")
                public String one(@PathVariable Long id) { return "b"; }
            }
            """;

    @Test
    void declaredInSpec_parsesVerbQualifiedPathsNormalized() {
        var declared = query.declaredInSpec(SPEC);
        assertThat(declared).contains(
                new Endpoint("POST", "/books"),
                new Endpoint("GET", "/books"),
                new Endpoint("GET", "/books/{}"),
                new Endpoint("POST", "/loans"),
                new Endpoint("POST", "/loans/{}/return"),
                // query string stripped
                new Endpoint("GET", "/loans"));
    }

    @Test
    void builtInOutput_combinesClassPrefixWithMethodMappings() {
        var built = query.builtInOutput(Map.of("src/main/java/BookController.java", BOOK_CONTROLLER));
        assertThat(built).isPresent();
        assertThat(built.get()).contains(
                new Endpoint("POST", "/books"),
                new Endpoint("GET", "/books"),
                new Endpoint("GET", "/books/{}"));
    }

    @Test
    void missingEndpoints_reportsSpecNamedEndpointsWithoutMappings() {
        List<Endpoint> missing = query.missingEndpoints(SPEC,
                Map.of("src/main/java/BookController.java", BOOK_CONTROLLER));
        assertThat(missing).contains(
                new Endpoint("POST", "/loans"),
                new Endpoint("POST", "/loans/{}/return"),
                new Endpoint("GET", "/loans"));
        assertThat(missing).doesNotContain(new Endpoint("POST", "/books"));
    }

    @Test
    void missingEndpoints_emptyWhenAllCovered() {
        String loanController = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping("/loans")
                public class LoanController {
                    @PostMapping
                    public String create(@RequestBody String l) { return l; }
                    @PostMapping("/{id}/return")
                    public String ret(@PathVariable Long id) { return "ok"; }
                    @GetMapping
                    public String list(@RequestParam Long memberId) { return "[]"; }
                }
                """;
        List<Endpoint> missing = query.missingEndpoints(SPEC, Map.of(
                "src/main/java/BookController.java", BOOK_CONTROLLER,
                "src/main/java/LoanController.java", loanController));
        assertThat(missing).isEmpty();
    }

    @Test
    void genericRequestMappingOnMethod_countsAsAnyVerb() {
        String controller = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class C {
                    @RequestMapping("/books")
                    public String any() { return "x"; }
                }
                """;
        List<Endpoint> missing = query.missingEndpoints(
                "POST /books and GET /books", Map.of("C.java", controller));
        assertThat(missing).isEmpty();
    }

    @Test
    void nonLiteralMappingPath_makesTheQueryAbstain() {
        String controller = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class C {
                    static final String PATH = "/books";
                    @GetMapping(C.PATH)
                    public String list() { return "[]"; }
                }
                """;
        assertThat(query.missingEndpoints("GET /books and POST /loans", Map.of("C.java", controller)))
                .isEmpty();
    }

    @Test
    void specWithoutVerbQualifiedEndpoints_selfGates() {
        assertThat(query.missingEndpoints("Build a calculator library with add and subtract.",
                Map.of("A.java", "public class A {}"))).isEmpty();
    }

    @Test
    void unavailableOutput_yieldsNoOpinion() {
        assertThat(query.missingEndpoints(SPEC, null)).isEmpty();
        assertThat(query.missingEndpoints(SPEC, Map.of())).isEmpty();
    }

    @Test
    void workItems_renderVerbAndPath() {
        List<String> items = query.missingEndpointWorkItems(
                "POST /loans creates a loan", Map.of("A.java", "public class A {}"));
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).contains("POST /loans").contains("no request mapping");
    }

    @Test
    void endpointFromWorkItem_invertsOwnTemplate_andRejectsOtherText() {
        // Round-trip: every work item the query renders must parse back to its endpoint —
        // the promotion guard recognizes endpoint work items by this inversion.
        List<String> items = query.missingEndpointWorkItems(
                "POST /loans creates a loan; POST /loans/{id}/return marks returned",
                Map.of("A.java", "public class A {}"));
        assertThat(items).hasSize(2);
        assertThat(query.endpointFromWorkItem(items.get(0)))
                .contains(new Endpoint("POST", "/loans"));
        assertThat(query.endpointFromWorkItem(items.get(1)))
                .contains(new Endpoint("POST", "/loans/{}/return"));

        assertThat(query.endpointFromWorkItem("Implement POST /loans with validation")).isEmpty();
        assertThat(query.endpointFromWorkItem(null)).isEmpty();
    }

    @Test
    void isBuilt_decidesFromMappings_abstainsWithoutOutput() {
        String controller = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                @RequestMapping("/loans")
                public class LoanController {
                    @PostMapping public String lend() { return "ok"; }
                }
                """;
        Endpoint lend = new Endpoint("POST", "/loans");
        Endpoint ret = new Endpoint("POST", "/loans/{}/return");

        assertThat(query.isBuilt(lend, Map.of("LoanController.java", controller))).contains(true);
        assertThat(query.isBuilt(ret, Map.of("LoanController.java", controller))).contains(false);
        assertThat(query.isBuilt(lend, null)).isEmpty();
        assertThat(query.isBuilt(lend, Map.of())).isEmpty();
        // Ungroundable mapping path (constant, not literal) — no opinion, same as the closure edge.
        String ungrounded = """
                package a;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class C {
                    static final String PATH = "/x";
                    @GetMapping(C.PATH)
                    public String x() { return "x"; }
                }
                """;
        assertThat(query.isBuilt(lend, Map.of("C.java", ungrounded))).isEmpty();
    }

    /**
     * T1-HV: field run 2026-12-08_14-37-45 -- a subgoal's criteria named concrete ids ("GET /books/999999999 returns
     * HTTP 404") and the structural check compared them literally with the mapped {@code /books/{id}}: the subgoal,
     * all five criteria passing, was refused nine times and the run ended at the deadline. A mapped variable serves
     * any one segment, as the routing does; a path no mapping can serve is still refused.
     */
    @Test
    void aCriterionNamingAConcreteId_isServedByTheMappedVariable() {
        Map<String, String> output = Map.of(
                "BookController.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/books")
                        public class BookController {
                            @GetMapping("/{id}") public String get(@PathVariable Long id) { return ""; }
                        }
                        """,
                "MemberController.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/members")
                        public class MemberController {
                            @GetMapping("/{id}") public String get(@PathVariable Long id) { return ""; }
                        }
                        """,
                "LoanController.java", """
                        package a;
                        import org.springframework.web.bind.annotation.*;
                        @RestController
                        @RequestMapping("/loans")
                        public class LoanController {
                            @PostMapping("/{id}/return") public String ret(@PathVariable Long id) { return ""; }
                        }
                        """);
        for (String criterion : List.of(
                "GET /books/999999999 returns HTTP 404 with JSON body {\"message\":\"...\"}",
                "GET /members/999999999 returns HTTP 404 with JSON body {\"message\":\"...\"}",
                "POST /loans/999999999/return returns HTTP 404 with JSON body {\"message\":\"...\"}")) {
            assertThat(query.declaredInSpec(criterion)).isNotEmpty()
                    .allSatisfy(endpoint -> assertThat(query.isBuilt(endpoint, output)).as(criterion).contains(true));
        }
        assertThat(query.isBuilt(new Endpoint("GET", "/books/1/reviews"), output)).contains(false);
        assertThat(query.isBuilt(new Endpoint("GET", "/authors/1"), output)).contains(false);
        assertThat(query.isBuilt(new Endpoint("DELETE", "/books/1"), output)).contains(false);
        assertThat(query.missingEndpoints("Expose GET /books/42 and GET /authors/7.", output))
                .containsExactly(new Endpoint("GET", "/authors/7"));
    }

    @Test
    void normalizePath_handlesVariablesQueryStringsAndSlashes() {
        assertThat(EndpointPaths.normalizePath("/loans?memberId=42")).isEqualTo("/loans");
        assertThat(EndpointPaths.normalizePath("/books/{bookId}")).isEqualTo("/books/{}");
        assertThat(EndpointPaths.normalizePath("books//list/")).isEqualTo("/books/list");
        assertThat(EndpointPaths.normalizePath("/")).isNull();
        assertThat(EndpointPaths.normalizePath("  ")).isNull();
    }
}
