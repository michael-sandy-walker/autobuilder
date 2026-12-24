package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.SpecificationReadingCapability;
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
import com.walpro.autobuilder.run.goal.SeedRequirements;
import com.walpro.autobuilder.util.ClassDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Autobuilder's own reading of a specification: the model splits it and marks each line in one call. The prompt was
 * measured on five projects' seeds on 2026-09-24; on 2026-09-25 a line about what the delivered tests must assert moved
 * from rule to check, after a run finished with three entry points asserted only as non-null and closure never asked.
 */
@Component
@RequiredArgsConstructor
public class BuiltInSpecificationReader implements SpecificationReadingCapability {

    private static final String CHECK = "check:";

    static final String SYSTEM_PROMPT = """
            You split a software specification into its obligations: one obligation per line, nothing else.

            Each line must stand alone. Carry the subject into it: write "GET /books/{id} returns 404 when the book is absent", never "404 if absent". One claim per line: where a sentence lists several things ("a menu with Start, Pause and Exit"), write one line for each. Use the specification's own words and values; never add a requirement, a value or a name it does not state. Leave out titles, greetings and sentences that only describe the task ("Your task is ...").

            Then mark each line with exactly one prefix:

            "check:" -- the finished result can be examined for it -- by reading the code, running the program, or calling it. Most lines are this.
            "rule:" -- it says HOW the work is to be done, or how to behave while doing it, and no inspection of the finished result could confirm it. Examples: "Work inside the project as it is.", "If a test fails, the test is what is wrong.", "Do not assume a result; observe it."
            "gate: tests" -- it says that the project's own test suite passes. Only a line whose whole claim is that the tests pass gets this prefix, followed by that claim in the specification's words. A line saying what the tests must cover is check:, not gate: tests.

            A line saying what the delivered code or tests must contain, assert or do is check:, even when it is phrased as an instruction ("A test must assert the value it returns", "Add tests under src/test/java"): reading the result answers it. A line forbidding changes to something that already exists is rule:, because the finished result alone does not show what was changed.

            When unsure between check: and rule:, write check:.

            Output only the lines, each starting with its prefix exactly as written above: "check:", "rule:" or "gate: tests". No numbering, no headings, no blank lines, no commentary.
            """;

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "specification-reading"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInSpecificationReader.class))),
                "Autobuilder's reading of a specification's obligations",
                Set.of(new CapabilityType("autobuilder", "specification-reading", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        String user = "SPECIFICATION:\n" + request.specification();
        if (!request.leftOut().isEmpty()) {
            user += "\n\nAn earlier split left out part of the specification's OBJECTIVE. The lines must "
                    + "also carry: " + String.join("; ", request.leftOut());
        }
        String reply;
        try (var purpose = LlmCallContext.scopeIfUnscoped("seed-obligations")) {
            var response = llmClient.ask(List.of(new Message("system", SYSTEM_PROMPT), new Message("user", user)));
            reply = response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
        List<Obligation> read = read(reply);
        return new CapabilityResult.Success<>(read.isEmpty() ? new Unusable("the reply holds no obligation", reply)
                : new Read(read), List.of(), Map.of());
    }

    /** The reply's lines by their prefix; one with no known prefix is a check, which can only add a question. */
    static List<Obligation> read(String reply) {
        List<Obligation> out = new ArrayList<>();
        if (reply == null) return out;
        for (String raw : reply.split("\\R")) {
            String line = raw.strip().replaceFirst("^(?:[-*]|\\d+[.)])\\s+", "");
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("```")) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (SeedRequirements.isRule(line)) {
                add(out, Kind.RULE, line.substring(SeedRequirements.RULE_MARKER.length()).strip());
            } else if (lower.startsWith(SeedRequirements.GATE_MARKER)) {
                String rest = line.substring(SeedRequirements.GATE_MARKER.length()).strip();
                if (rest.toLowerCase(Locale.ROOT).startsWith(SeedRequirements.GATE_TESTS)) {
                    rest = rest.substring(SeedRequirements.GATE_TESTS.length()).strip();
                }
                out.add(new Obligation(Kind.TESTS_PASS, rest));
            } else {
                add(out, Kind.CHECK, lower.startsWith(CHECK) ? line.substring(CHECK.length()).strip() : line);
            }
        }
        return out;
    }

    private static void add(List<Obligation> out, Kind kind, String text) {
        if (!text.isEmpty()) out.add(new Obligation(kind, text));
    }
}
