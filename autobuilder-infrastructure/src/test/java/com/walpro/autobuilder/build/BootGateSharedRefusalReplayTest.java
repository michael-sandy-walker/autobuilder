package com.walpro.autobuilder.build;

import com.walpro.autobuilder.structure.EndpointSurfaceQuery;
import com.walpro.autobuilder.structure.SpecEndpointBehaviourQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T2-FP: when the running application gives every route the same refusal, the gate states that once instead of
 * judging each route and criterion alone.
 *
 * <p>Replays the boot gate's looks at 17:03 and 17:14 in firestarter run {@code 2026-12-07_16-51-43}: the run's
 * specification, the four criteria the 17:14 work item quoted, and a stand-in ({@link BootGateProbeServer}) that
 * answers every route of the specification 404, as the run's application did. The run's tree was not kept; the
 * sources here are laid out as the gate's own scan-reach sentence at 17:14 describes them (the application class in
 * {@code com.example.library.domain}, the controllers in {@code com.example.library.controller}), and at 17:03 as the
 * run's analysis describes them (no controller yet).
 */
class BootGateSharedRefusalReplayTest {

    @TempDir
    Path tempDir;

    /** The firestarter v3 specification the run evolved toward (data/firestarter/bootstrap/seed.txt). */
    private static final String SPEC = """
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

            Success statuses: a create returns HTTP 201 with the created object as the body; a successful read returns HTTP 200;
            a successful return of a loan returns HTTP 200.
            """;

    /** The criteria the 17:14 work item quoted as contradicted, verbatim. */
    private static final List<String> CRITERIA = List.of(
            "POST /books returns HTTP 400 — Invalid input returns HTTP 400 with JSON body {\"message\": \"<reason>\"}",
            "POST /members returns HTTP 400 — Invalid input returns HTTP 400 with JSON body {\"message\": \"<reason>\"}",
            "POST /loans returns HTTP 400 — Invalid input returns HTTP 400 with JSON body {\"message\": \"<reason>\"}",
            "GET /books returns HTTP 200 with a JSON array of all books");

    @Test
    void look1714_everyRouteAnswered404_isOneItemNamingTheScanFact_andNoCriterionIsJudged() throws Exception {
        source("domain/LibraryApplication.java", "package com.example.library.domain;\n"
                + "@SpringBootApplication\npublic class LibraryApplication {}\n");
        controller("Book", "/books");
        controller("Member", "/members");
        controller("Loan", "/loans");
        packagedAfterSources();

        var look = gate().observeBootsAndServes("cycle-replay", SPEC, CRITERIA, false);

        assertThat(look.refutation()).isPresent();
        var refutation = look.refutation().get();
        assertThat(refutation.isAttributed()).isFalse();
        assertThat(refutation.description())
                .contains("none of the routes asked of it is reachable")
                .contains("GET /books").contains("POST /books").contains("POST /members").contains("POST /loans")
                .contains("all answered 404")
                .contains("LibraryApplication").contains("BookController").contains("com.example.library.domain")
                .doesNotContain("acceptance criteria fail")
                .doesNotContain("spec-named endpoint(s) fail");
        assertThat(look.launchedAndServed()).isFalse();
        assertThat(look.criteriaObservedPassing()).isEmpty();
        assertThat(look.claimsObservedPassing()).isEmpty();
    }

    @Test
    void look1703_noControllerYet_isStillOneItem_withoutACauseTheSourcesDoNotShow() throws Exception {
        source("domain/LibraryApplication.java", "package com.example.library.domain;\n"
                + "@SpringBootApplication\npublic class LibraryApplication {}\n");
        source("domain/Book.java", "package com.example.library.domain;\npublic class Book {}\n");
        packagedAfterSources();

        var look = gate().observeBootsAndServes("cycle-replay", SPEC, CRITERIA, false);

        assertThat(look.refutation()).isPresent();
        assertThat(look.refutation().get().isAttributed()).isFalse();
        assertThat(look.refutation().get().description())
                .contains("none of the routes asked of it is reachable")
                .doesNotContain("lie outside")
                .doesNotContain("acceptance criteria fail");
    }

    @Test
    void whereSomeRoutesAnswer_theRouteAndCriterionJudgementsStay() throws Exception {
        // The stand-in answers /items 200 and /missing 404: one route is reachable, so nothing is shared.
        Files.createDirectories(tempDir.resolve("target"));
        Files.writeString(tempDir.resolve("target/app.jar"), "not a real archive");

        var look = gate().observeBootsAndServes("cycle-replay",
                "Build a REST service exposing GET /items and GET /missing endpoints.",
                List.of("GET /missing returns HTTP 200 with the list"), false);

        assertThat(look.refutation()).isPresent();
        assertThat(look.refutation().get().description())
                .contains("GET /missing answers 404")
                .doesNotContain("none of the routes asked of it is reachable");
    }

    @Test
    void theSharedRefusal_needsTwoRoutes_oneStatus_andOneRequestWithoutABody() {
        var answers = new ArtifactLauncher.RouteAnswers();
        answers.answered("GET", "/books", 404, false);
        assertThat(answers.sharedRefusal()).isEmpty();                       // one route says nothing shared

        answers.answered("POST", "/books", 404, true);
        assertThat(answers.sharedRefusal()).isEqualTo(OptionalInt.of(404));

        var bodiesOnly = new ArtifactLauncher.RouteAnswers();
        bodiesOnly.answered("POST", "/books", 400, true);
        bodiesOnly.answered("POST", "/members", 400, true);
        assertThat(bodiesOnly.sharedRefusal()).isEmpty();                    // may be the derived bodies refused

        var mixed = new ArtifactLauncher.RouteAnswers();
        mixed.answered("GET", "/books", 404, false);
        mixed.answered("GET", "/members", 200, false);
        assertThat(mixed.sharedRefusal()).isEmpty();

        var served = new ArtifactLauncher.RouteAnswers();
        served.answered("GET", "/books", 200, false);
        served.answered("GET", "/members", 200, false);
        assertThat(served.sharedRefusal()).isEmpty();

        var locked = new ArtifactLauncher.RouteAnswers();
        locked.answered("GET", "/books", 401, false);
        locked.answered("POST", "/books", 401, true);
        assertThat(locked.sharedRefusal()).isEqualTo(OptionalInt.of(401));   // the class, not 404 alone
    }

    private LaunchingBootGate gate() {
        BuildExecutor buildExecutor = mock(BuildExecutor.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.resolveWorkingDir(tempDir.toString())).thenReturn(tempDir.toString());
        String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        String testClasses = new File(BootGateProbeServer.class.getProtectionDomain()
                .getCodeSource().getLocation().getPath()).getAbsolutePath();
        String command = javaBin + " -cp " + testClasses + " " + BootGateProbeServer.class.getName() + " {port}";
        LaunchingBootGate gate = new LaunchingBootGate(true, command, "", 30_000, 3000, buildExecutor, new EndpointSurfaceQuery());
        gate.setFileBasePath(tempDir.toString());
        gate.setCriterionProbeSynthesizer(new CriterionProbeSynthesizer(null));
        gate.setSpecBehaviourQuery(new SpecEndpointBehaviourQuery());
        return gate;
    }

    private void controller(String name, String route) throws Exception {
        source("controller/" + name + "Controller.java", "package com.example.library.controller;\n"
                + "@RestController\n@RequestMapping(\"" + route + "\")\npublic class " + name + "Controller {\n"
                + "    @GetMapping public String list() { return \"\"; }\n"
                + "    @PostMapping public String create() { return \"\"; }\n}\n");
    }

    private void source(String path, String content) throws Exception {
        Path file = tempDir.resolve("src/main/java/com/example/library").resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void packagedAfterSources() throws Exception {
        long past = System.currentTimeMillis() - 60_000;
        try (var walk = Files.walk(tempDir.resolve("src"))) {
            walk.forEach(p -> p.toFile().setLastModified(past));
        }
        Files.createDirectories(tempDir.resolve("target"));
        Files.writeString(tempDir.resolve("target/app.jar"), "not a real archive");
    }
}
