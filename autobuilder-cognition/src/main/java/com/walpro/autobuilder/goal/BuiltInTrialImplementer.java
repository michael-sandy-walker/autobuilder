package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.TrialImplementationCapability;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Autobuilder's own throwaway implementation of a change: one prompt with the whole sources, asked again with what was wrong. */
@Component
@RequiredArgsConstructor
public class BuiltInTrialImplementer implements TrialImplementationCapability {

    static final String SPIKE_SYSTEM = """
            You write the change a specification asks for, in an existing project. Write the full new content of every \
            source file you add or change under src/main/, each in a fenced block whose opening line names its path in \
            brackets, for example:
            ```java [src/main/java/org/example/Thing.java]
            Do not write or change any test. Keep every existing declaration the specification says to keep.""";

    static final String REPAIR_SYSTEM = SPIKE_SYSTEM + """

            Some claims about the change are listed below. Earlier implementations of the same specification did not \
            meet them; meet them as well as everything else the specification says, as the specification words them.""";

    static final String NO_CHANGE = "YOUR ANSWER CHANGED NO SOURCE FILE: it held no fenced block whose opening line names a"
            + " path under src/main/. Write the change itself, as the full files.";

    private static final Pattern HEADER = Pattern.compile("^```\\w*\\s*\\[([^\\]]+)\\]\\s*$");

    private final ModelPort llmClient;

    @Value("${autobuilder.evaluation.fileContentBudgetChars:40000}")
    private int fileContentBudgetChars = 40000;

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "trial-implementation"),
                new CapabilityVersion(ClassDigest.shortOf(BuiltInTrialImplementer.class))), "Autobuilder's throwaway implementation of a change",
                Set.of(new CapabilityType("autobuilder", "trial-implementation", 1)), Set.of(), Set.of(CONTRACT), Set.of(),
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
            return new CapabilityResult.Success<>(implement(request), List.of(), Map.of());
        } catch (RuntimeException e) {
            return new CapabilityResult.Failure<>("MODEL_CALL_FAILED", String.valueOf(e.getMessage()), true);
        }
    }

    private Answer implement(Request request) {
        boolean repair = !request.missed().isEmpty();
        StringBuilder user = new StringBuilder("SPECIFICATION:\n" + request.specification()
                + "\n\nTHE PROJECT'S SOURCES AS THEY ARE NOW:\n" + PromptSources.listing(request.sources(), fileContentBudgetChars)
                + "\n\nTHE EXISTING TESTS:\n" + PromptSources.listing(request.tests(), fileContentBudgetChars));
        if (repair) {
            user.append("\n\nCLAIMS EARLIER IMPLEMENTATIONS DID NOT MEET:\n");
            request.missed().forEach(claim -> user.append("- ").append(claim).append('\n'));
        }
        if (request.objection() != null) user.append(objection(request.objection(), repair));
        String answer = ask(repair ? REPAIR_SYSTEM : SPIKE_SYSTEM, user.toString(),
                repair ? "derived-test-repair" : "derived-test-spike");
        Map<String, String> files = filesOf(answer);
        return files.isEmpty() ? new Unusable("the answer held no file", answer) : new Change(files, answer);
    }

    private static String objection(Objection objection, boolean repair) {
        String earlier = objection.earlier().transcript();
        return switch (objection.finding()) {
            case CHANGES_NO_SOURCE -> "\n\nYOUR EARLIER ANSWER:\n" + earlier + "\n\n" + NO_CHANGE;
            case DOES_NOT_COMPILE -> "\n\nYOUR EARLIER " + (repair ? "CHANGE" : "ANSWER") + ":\n" + earlier
                    + "\n\nIT DID NOT COMPILE:\n" + objection.said();
            case CLAIMS_NOT_MET -> "\n\nYOUR CURRENT CHANGE:\n" + earlier + "\n\nCHECKS OF THOSE CLAIMS STILL"
                    + " FAIL, AS THE TEST RUNNER REPORTED THEM:\n" + objection.said();
        } + "\nWrite the corrected full files.";
    }

    private String ask(String system, String user, String label) {
        try (var purpose = LlmCallContext.scopeIfUnscoped(label)) {
            var reply = llmClient.ask(List.of(new Message("system", system), new Message("user", user)));
            return reply == null || reply.getBody() == null ? "" : reply.getBody().getFirstContent();
        }
    }

    /** Path blocks of an answer: a file runs from its header to the last bare fence before the next header. */
    static Map<String, String> filesOf(String answer) {
        Map<String, String> out = new LinkedHashMap<>();
        if (answer == null) return out;
        // A header or closing fence starts at column 0: indented, the same text is the code's own (an edit form's
        // sources write fenced examples in their strings and comments).
        String[] lines = answer.split("\n", -1);
        List<Integer> heads = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) if (HEADER.matcher(lines[i].stripTrailing()).matches()) heads.add(i);
        for (int n = 0; n < heads.size(); n++) {
            int h = heads.get(n);
            int end = n + 1 < heads.size() ? heads.get(n + 1) : lines.length;
            int close = -1;
            for (int i = h + 1; i < end; i++) if (lines[i].stripTrailing().equals("```")) close = i;
            if (close < 0) continue;
            Matcher m = HEADER.matcher(lines[h].stripTrailing());
            m.matches();
            out.put(m.group(1).strip(), String.join("\n", Arrays.copyOfRange(lines, h + 1, close)) + "\n");
        }
        return out;
    }
}
