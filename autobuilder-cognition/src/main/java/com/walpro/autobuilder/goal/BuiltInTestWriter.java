package com.walpro.autobuilder.goal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.TestWritingCapability;
import com.walpro.autobuilder.client.LlmCallContext;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure;
import com.walpro.autobuilder.port.Message;
import com.walpro.autobuilder.port.ModelPort;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autobuilder's own test writer: one prompt splits a requirement into claims, one more writes each claim's test. The
 * one-pass writing of a whole requirement's test was right 6 times in 27; claims were right 120 times in 125 (T6-U).
 */
@Component
@RequiredArgsConstructor
public class BuiltInTestWriter implements TestWritingCapability {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String SOURCES = """
            For each claim say where its expected outcome comes from:
            - STATED: the requirement or the specification gives it -- copy the words that give it;
            - ENVIRONMENT: a fact about the language runtime or its standard library (for example which methods a \
            standard class declares) -- a test will compute it from the runtime;
            - OPEN: the wording does not fix it.
            Use only situations the requirement or the specification names or plainly implies; never invent an input form.
            Answer with JSON only: [{"claim": "...", "source": "STATED|ENVIRONMENT|OPEN", "words": "..."}]""";

    static final String DECOMPOSE_SYSTEM = "You split ONE requirement of a change to an existing project into atomic "
            + "claims a test can check. A claim is one situation (an input) and one expected outcome.\n" + SOURCES;

    static final String WRITE_SYSTEM = """
            You write ONE test class with ONE test method for ONE claim about a change to an existing project. The \
            code that meets it has not been written yet: write the test from the claim, the requirement and the \
            specification, so that it fails until the code does what the claim says.
            - Check exactly this claim -- its situation and its expected outcome -- and nothing else.
            - Assert only what the claim's source gives. A fact about the runtime (an ENVIRONMENT claim) is computed in \
            the test from the runtime itself, for example by reflection -- never written out as a literal list or value.
            - Do not name a type, method or value the specification and the declarations shown do not name; where the \
            result's type is not named, do not name it.
            - Use the same language, libraries and assertion style as the existing tests shown.
            Answer with the one file in a fenced block whose opening line names its path in brackets, as shown.""";

    static final String REWRITE_SYSTEM = WRITE_SYSTEM + """


            Your earlier test for this claim was run against an implementation written from the same specification, \
            and the report of that run is shown. That implementation may itself be wrong. Correct the test where IT is \
            wrong -- how it builds its input, how it calls the code, what it names -- and keep the claim's expected \
            outcome exactly as the claim and the specification give it.""";

    private final ModelPort llmClient;

    @Value("${autobuilder.evaluation.fileContentBudgetChars:40000}")
    private int fileContentBudgetChars = 40000;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "test-writing"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInTestWriter.class))), "Autobuilder's writing of tests from a requirement's wording",
                Set.of(new CapabilityType("autobuilder", "test-writing", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    /** A model that cannot be reached is a failed call, not an answer: nothing may be concluded from it. */
    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        try {
            return new CapabilityResult.Success<>(switch (request) {
                case Claims claims -> claims(claims);
                case Write write -> write(write);
            }, List.of(), Map.of());
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
    }

    /** The requirement's claims with a source; OPEN ones dropped (the wording does not fix them). */
    private Answer claims(Claims request) {
        String answer = ask(DECOMPOSE_SYSTEM, "REQUIREMENT:\n" + request.requirement() + "\n\n" + context(request.material()),
                "derived-test-claims");
        List<Map<String, Object>> listed = jsonList(answer);
        if (listed.isEmpty()) return new Unusable("the answer lists no claims", answer);
        List<Claim> out = new ArrayList<>();
        for (Map<String, Object> c : listed) {
            String text = String.valueOf(c.getOrDefault("claim", "")).strip();
            String source = String.valueOf(c.getOrDefault("source", "OPEN")).strip().toUpperCase(Locale.ROOT);
            if (text.isEmpty() || source.equals("OPEN")) continue;
            out.add(new Claim(text, source.equals("ENVIRONMENT") ? Source.ENVIRONMENT : Source.STATED,
                    String.valueOf(c.getOrDefault("words", ""))));
        }
        return new Found(out);
    }

    private Answer write(Write request) {
        Claim claim = request.claim();
        Earlier earlier = request.earlier();
        Map<String, String> tests = earlier == null ? request.material().tests() : Map.of(earlier.path(), earlier.content());
        String header = header(request.name(), List.copyOf(tests.keySet()));
        String asked = "CLAIM (" + claim.source() + "): " + claim.text() + "\nWORDS THAT GIVE IT: " + claim.words()
                + "\n\nREQUIREMENT:\n" + request.requirement() + "\n\n" + context(request.material())
                + (earlier == null ? "" : "\n\nYOUR EARLIER TEST:\n" + header + "\n" + earlier.content()
                + "```\n\nTHE RUN ON ONE IMPLEMENTATION REPORTED:\n" + (earlier.report().isBlank() ? "(nothing)" : earlier.report()))
                + "\n\nName the class " + request.name() + ". Open the block exactly as:\n" + header;
        String answer = ask(earlier == null ? WRITE_SYSTEM : REWRITE_SYSTEM, asked,
                earlier == null ? "derived-test" : "derived-test-rewrite");
        return located(answer, request.name(), tests).<Answer>map(w -> w)
                .orElseGet(() -> new Unusable("the answer held no test file named " + request.name(), answer));
    }

    private String context(Material m) {
        return "SPECIFICATION:\n" + m.specification() + "\n\nTHE PROJECT'S DECLARATIONS AS THEY ARE NOW (bodies left out):\n"
                + PromptSources.listing(m.declarations(), fileContentBudgetChars) + "\n\nTHE EXISTING TESTS:\n"
                + PromptSources.listing(m.tests(), fileContentBudgetChars);
    }

    private String ask(String system, String user, String label) {
        try (var purpose = LlmCallContext.scopeIfUnscoped(label)) {
            var reply = llmClient.ask(List.of(new Message("system", system), new Message("user", user)));
            return reply == null || reply.getBody() == null ? "" : reply.getBody().getFirstContent();
        }
    }

    /** The first JSON list of objects in a model's answer. */
    static List<Map<String, Object>> jsonList(String answer) {
        if (answer == null) return List.of();
        for (int i = answer.indexOf('['); i >= 0; i = answer.indexOf('[', i + 1)) {
            for (int j = answer.lastIndexOf(']'); j > i; j = answer.lastIndexOf(']', j - 1)) {
                try {
                    return JSON.readValue(answer.substring(i, j + 1), new TypeReference<List<Map<String, Object>>>() {});
                } catch (Exception ignored) {
                    // a shorter span may parse
                }
            }
        }
        return List.of();
    }

    /** The opening of the block the model is asked for: beside the existing tests, under the test root. */
    static String header(String name, List<String> testPaths) {
        String dir = testPaths.isEmpty() ? "src/test" : dirOf(testPaths.get(0));
        String ext = testPaths.isEmpty() ? "" : extOf(testPaths.get(0));
        String lang = ext.isEmpty() ? "" : ext.substring(1);
        return "```" + lang + " [" + dir + "/" + name + ext + "]";
    }

    /**
     * The answer's file for {@code name}. One file is asked for, so its text runs from the first fence to the LAST one:
     * a test of an edit form writes fences inside its own strings. The path is the block's header when it names
     * {@code name}; otherwise -- the local model often writes a bare fenced block -- beside the existing test whose
     * first line it shares (its package, in the projects seen so far), else beside the first.
     */
    static Optional<Written> located(String answer, String name, Map<String, String> tests) {
        if (answer == null) return Optional.empty();
        Matcher open = Pattern.compile("(?m)^[ \\t]*```([^\\n]*)\\n").matcher(answer);
        if (!open.find()) return Optional.empty();
        int close = answer.lastIndexOf("```");
        if (close <= open.end()) return Optional.empty();
        String content = answer.substring(open.end(), close);
        if (!content.contains(name)) return Optional.empty();
        // The header's path on a line of its own under the fence (14 of 1268 kept tests, none of them compiling): the
        // path is that line's, and the line is not the test's.
        Matcher own = Pattern.compile("\\A[ \\t]*\\[([^\\]\\n]+)\\][ \\t]*\\n").matcher(content);
        if (own.find() && fileName(own.group(1).strip()).startsWith(name + ".")) {
            return Optional.of(new Written(own.group(1).strip(), content.substring(own.end())));
        }
        Matcher bracket = Pattern.compile("\\[([^\\]]+)\\]").matcher(open.group(1));
        if (bracket.find() && fileName(bracket.group(1).strip()).startsWith(name + ".")) {
            return Optional.of(new Written(bracket.group(1).strip(), content));
        }
        if (tests.isEmpty()) return Optional.empty();
        String first = firstLine(content);
        String beside = tests.entrySet().stream().filter(t -> firstLine(t.getValue()).equals(first))
                .map(Map.Entry::getKey).findFirst().orElse(tests.keySet().iterator().next());
        return Optional.of(new Written(dirOf(beside) + "/" + name + extOf(beside), content));
    }

    private static String firstLine(String text) {
        for (String l : text.split("\\R")) if (!l.isBlank()) return l.strip();
        return "";
    }

    private static String fileName(String path) {
        String p = path.replace('\\', '/');
        return p.substring(p.lastIndexOf('/') + 1);
    }

    private static String dirOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String extOf(String path) {
        String f = fileName(path);
        int dot = f.lastIndexOf('.');
        return dot < 0 ? "" : f.substring(dot);
    }
}
