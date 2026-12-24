package com.walpro.autobuilder.core.stuck;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.api.DiagnosisCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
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
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Autobuilder's own proposal of commands: one prompt, answered as JSON. Measured before it was wired (2026-09-26,
 * {@code scripts/terminal_agent_replay.py}): of the six archived questions reading the declarations left open, its commands
 * answered four.
 */
@Component
@RequiredArgsConstructor
public class BuiltInDiagnostician implements DiagnosisCapability {

    /** Files named in the prompt at most; a longer list crowds out the failure. */
    private static final int FILES_SHOWN = 400;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{.*}", Pattern.DOTALL);

    static final String SYSTEM = "You answer questions about a Java project by choosing shell commands to run in a"
            + " READ-ONLY copy of it. You cannot change any file, and nothing you choose may run the project's code."
            + " Reply with JSON only.";

    private final ModelPort llmClient;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "diagnosis"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInDiagnostician.class))), "Autobuilder's choice of commands that show a missing fact",
                Set.of(new CapabilityType("autobuilder", "diagnosis", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
                Optional.of(VerificationProcedure.CONTRACT_TEST));
    }

    @Override
    public Duration longestInvocation() {
        return llmClient.longestAsk();
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        String reply;
        try (var scope = LlmCallContext.scope("terminal-agent", request.cycle())) {
            var response = llmClient.ask(List.of(new Message("system", SYSTEM), new Message("user", prompt(request))));
            reply = response == null || response.getBody() == null ? null : response.getBody().getFirstContent();
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
        return new CapabilityResult.Success<>(read(reply), List.of(), Map.of());
    }

    private static String prompt(Request request) {
        return "The build keeps failing the same way, and reading the project's declarations did not settle why.\n\n"
                + "Failure: " + request.failure() + "\n\n"
                + "The compiler's own output (paths are as the build saw them; in the copy they are relative):\n"
                + request.compilerOutput() + "\n\n"
                + "The copy holds these files (candidate/ is the change that failed; the rest is the project as it stands):\n"
                + String.join("\n", request.files().stream().sorted().limit(FILES_SHOWN).toList()) + "\n\n"
                + "Which fact would let the next change succeed? Choose at most " + request.commands() + " commands that show it.\n"
                + "Allowed programs: " + String.join(", ", new TreeSet<>(request.programs()))
                + ". No shell: no pipes, redirects or globs. Paths relative to the copy.\n"
                + "Reply as JSON: {\"question\": \"<the fact you are looking for>\", \"commands\": [[\"grep\", \"-n\", \"x\", \"path\"], ...]}";
    }

    private static Answer read(String reply) {
        Matcher m = JSON_OBJECT.matcher(reply == null ? "" : reply);
        if (!m.find()) return new Unusable("the reply holds no JSON object", reply);
        JsonNode parsed;
        try {
            parsed = MAPPER.readTree(m.group());
        } catch (Exception e) {
            return new Unusable("the reply's JSON cannot be read", reply);
        }
        List<List<String>> commands = new ArrayList<>();
        for (JsonNode command : parsed.path("commands")) {
            List<String> argv = new ArrayList<>();
            command.forEach(a -> argv.add(a.asText()));
            commands.add(argv);
        }
        return new Proposed(parsed.path("question").asText(null), commands, reply);
    }
}
